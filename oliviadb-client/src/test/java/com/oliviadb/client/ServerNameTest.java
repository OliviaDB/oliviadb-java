// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A server whose certificate names {@code shop.internal}, reached as {@code localhost}
 * (OliviaDB/oliviadb#1111): the HTTP client checks the name it is given, and only that name, and
 * the chain as before.
 */
class ServerNameTest {
    @TempDir
    Path dir;

    private void keytool(String... args) throws Exception {
        String[] all = new String[args.length + 1];
        all[0] = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        System.arraycopy(args, 0, all, 1, args.length);
        Process p = new ProcessBuilder(all).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    private Path certificate(String name) throws Exception {
        String ks = dir.resolve(name + ".p12").toString();
        Path pem = dir.resolve(name + ".pem");
        keytool(
                "-genkeypair",
                "-alias",
                "s",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=shop",
                "-ext",
                "san=dns:shop.internal",
                "-validity",
                "2",
                "-keystore",
                ks,
                "-storepass",
                "changeit",
                "-storetype",
                "PKCS12");
        keytool(
                "-exportcert",
                "-rfc",
                "-alias",
                "s",
                "-keystore",
                ks,
                "-storepass",
                "changeit",
                "-file",
                pem.toString());
        return pem;
    }

    private HttpsServer server(String name) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(dir.resolve(name + ".p12"))) {
            store.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        HttpsServer s = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setHttpsConfigurator(new HttpsConfigurator(ctx));
        s.createContext("/", x -> {
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        s.start();
        return s;
    }

    private static void get(URI url, Path ca, String serverName) {
        OliviaDbClient.Builder b =
                OliviaDbClient.builder(url).token("t").caFile(ca).retries(0).retryFor(Duration.ZERO);
        if (serverName != null) {
            b.serverName(serverName);
        }
        try (OliviaDbClient c = b.build()) {
            c.request("GET", "/v1/data/catalog", null);
        }
    }

    @Test
    void theGivenNameIsCheckedInPlaceOfTheUrlsHost() throws Exception {
        Path ca = certificate("good");
        Path other = certificate("other");
        HttpsServer s = server("good");
        try {
            URI url = URI.create("https://localhost:" + s.getAddress().getPort());
            get(url, ca, "shop.internal");
            assertThrows(OliviaDbException.class, () -> get(url, ca, null));
            assertThrows(OliviaDbException.class, () -> get(url, ca, "other.internal"));
            // The chain is still verified: the right name under another certificate is refused.
            assertThrows(OliviaDbException.class, () -> get(url, other, "shop.internal"));
        } finally {
            s.stop(0);
        }
    }

    @Test
    void aWildcardIsOneWholeLabel() {
        assertTrue(ServerNameTrust.matches("*.shop.internal", "a.shop.internal"));
        assertFalse(ServerNameTrust.matches("*.shop.internal", "shop.internal"));
        assertFalse(ServerNameTrust.matches("*.shop.internal", "a.b.shop.internal"));
        assertFalse(ServerNameTrust.matches("*.internal", "shop.internal"));
        assertFalse(ServerNameTrust.matches("a*.shop.internal", "ab.shop.internal"));
    }
}
