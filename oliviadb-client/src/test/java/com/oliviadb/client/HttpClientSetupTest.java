// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The HTTP client's CA file (issue 46) and its close (issue 53). */
class HttpClientSetupTest {
    @TempDir
    Path dir;

    /** A TLS server whose self-signed certificate (made with the JDK's keytool) is exported as PEM. */
    private HttpsServer tlsServer(Path pem) throws Exception {
        Path ks = dir.resolve("server.p12");
        String keytool =
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        run(
                keytool,
                "-genkeypair",
                "-alias",
                "s",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-dname",
                "CN=localhost",
                "-ext",
                "san=dns:localhost,ip:127.0.0.1",
                "-validity",
                "2",
                "-keystore",
                ks.toString(),
                "-storepass",
                "changeit",
                "-storetype",
                "PKCS12");
        run(
                keytool,
                "-exportcert",
                "-rfc",
                "-alias",
                "s",
                "-keystore",
                ks.toString(),
                "-storepass",
                "changeit",
                "-file",
                pem.toString());
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(ks)) {
            store.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        HttpsServer s = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setHttpsConfigurator(new HttpsConfigurator(ctx));
        s.createContext("/", x -> {
            byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        return s;
    }

    private static void run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    @Test
    void caFileTrustsTheServersCertificate() throws Exception {
        Path pem = dir.resolve("server.pem");
        HttpsServer s = tlsServer(pem);
        try {
            URI base = URI.create("https://localhost:" + s.getAddress().getPort());
            try (OliviaDbClient c =
                    OliviaDbClient.builder(base).apiKey("k").caFile(pem).build()) {
                assertTrue(c.request("GET", "/v1/x", null).path("ok").asBoolean());
            }
            // without it the JDK's roots do not know the certificate
            try (OliviaDbClient c = OliviaDbClient.builder(base).apiKey("k").build()) {
                OliviaDbException e = assertThrows(
                        OliviaDbException.UnavailableException.class, () -> c.request("GET", "/v1/x", null));
                assertInstanceOf(javax.net.ssl.SSLException.class, e.getCause());
            }
        } finally {
            s.stop(0);
        }
    }

    @Test
    void aBadCaFileFailsAtBuild() throws Exception {
        Path junk = Files.writeString(dir.resolve("junk.pem"), "not a certificate\n");
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> OliviaDbClient.builder(URI.create("https://localhost:1"))
                        .apiKey("k")
                        .caFile(junk)
                        .build());
        assertTrue(e.getMessage().contains("junk.pem"), e.getMessage());
        assertThrows(
                java.io.UncheckedIOException.class,
                () -> OliviaDbClient.builder(URI.create("https://localhost:1"))
                        .apiKey("k")
                        .caFile(dir.resolve("absent.pem"))
                        .build());
    }

    @Test
    void closeShutsTheHttpClientDownAndRefusesLaterRequests() throws Exception {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try (java.net.Socket x = ss.accept()) {
                    x.getInputStream().read(new byte[4096]);
                    x.getOutputStream()
                            .write("HTTP/1.1 200 OK\r\ncontent-length: 2\r\nconnection: close\r\n\r\n{}"
                                    .getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    // closed
                }
            });
            t.setDaemon(true);
            t.start();
            OliviaDbClient c = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + ss.getLocalPort()))
                    .apiKey("k")
                    .build();
            assertNotNull(c.request("GET", "/v1/x", null));
            c.close();
            c.close(); // twice is harmless
            assertThrows(IllegalStateException.class, () -> c.request("GET", "/v1/x", null));
            // The HttpClient says itself when its threads are done (JDK 21, HttpClient.awaitTermination);
            // their names and kinds differ between JDKs. JDK 17 to 20 have no way to shut one down.
            if (Runtime.version().feature() >= 21) {
                var field = OliviaDbClient.class.getDeclaredField("http");
                field.setAccessible(true);
                Object done = HttpClient.class
                        .getMethod("awaitTermination", java.time.Duration.class)
                        .invoke(field.get(c), java.time.Duration.ofSeconds(10));
                assertEquals(true, done, "the HttpClient is still running after close()");
            }
        }
    }
}
