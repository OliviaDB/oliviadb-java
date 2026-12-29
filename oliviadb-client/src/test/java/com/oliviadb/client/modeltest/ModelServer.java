// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.OliviaDbClient;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;

/**
 * A server of its own for a schema, started from {@code OLIVIADB_SERVER_BIN} (tools/test-server.sh): the service
 * {@code app} with a key that reads and writes and one that only reads. With {@code OLIVIADB_TEST_DIR} (a certificate
 * {@code server.pem}/{@code server.key} there) it serves the native protocol over TLS too.
 */
final class ModelServer implements AutoCloseable {
    static final String KEY = "model-test-key";
    static final String READ_KEY = "model-test-read-key";
    /** Of the service {@code plain}, for a schema that has a profile for it. */
    static final String PLAIN_KEY = "model-test-plain-key";

    /** Of the service {@code keeper}, which reads and writes, for a schema that has a profile for it. */
    static final String KEEPER_KEY = "model-test-keeper-key";

    final String url;
    final String nativeHost = "localhost";
    final int nativePort;
    final Path ca;
    private final Process process;

    static ModelServer start(Path dir, String schema) throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set: no server to start");
        return start(binary, dir, schema, "", ModelServer::freePort);
    }

    /** A server with more members in its configuration ({@code extra}: JSON members, each followed by a comma). */
    static ModelServer start(Path dir, String schema, String extra) throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set: no server to start");
        return start(binary, dir, schema, extra, ModelServer::freePort);
    }

    /** A port can be taken between its choice and the server's bind: then other ports, three times in all. */
    static ModelServer start(String binary, Path dir, String schema, String extra, Ports ports) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                return new ModelServer(binary, dir, schema, extra, ports);
            } catch (IllegalStateException e) {
                if (attempt == 3 || !e.getMessage().contains("Address already in use")) {
                    throw e;
                }
            }
        }
    }

    interface Ports {
        int next() throws IOException;
    }

    private ModelServer(String binary, Path dir, String schema, String extra, Ports ports) throws Exception {
        Files.writeString(dir.resolve("schema.olv"), schema);
        String certificates = System.getenv("OLIVIADB_TEST_DIR");
        boolean tls = certificates != null && Files.exists(Path.of(certificates, "server.pem"));
        int port = ports.next();
        nativePort = tls ? ports.next() : 0;
        ca = tls ? dir.resolve("server.pem") : null;
        String nativeConfig = "";
        if (tls) {
            Files.copy(Path.of(certificates, "server.pem"), ca, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.copy(
                    Path.of(certificates, "server.key"),
                    dir.resolve("server.key"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            nativeConfig = "\"native_listen\": \"127.0.0.1:" + nativePort + "\", \"tls\": {\"cert\": \"server.pem\","
                    + " \"key\": \"server.key\"},";
        }
        Files.writeString(dir.resolve("config.json"), """
                {"listen": "127.0.0.1:%d", "dir": "data", "schema": "schema.olv", %s %s
                 "api_keys": [
                  {"sha256": "%s", "tenant": "shop", "principal": "app", "scopes": ["read", "write"]},
                  {"sha256": "%s", "tenant": "shop", "principal": "app", "scopes": ["read"]},
                  {"sha256": "%s", "tenant": "shop", "principal": "plain", "scopes": ["read"]},
                  {"sha256": "%s", "tenant": "shop", "principal": "keeper", "scopes": ["read", "write"]}]}
                """.formatted(
                port, nativeConfig, extra, sha256(KEY), sha256(READ_KEY), sha256(PLAIN_KEY), sha256(KEEPER_KEY)));
        url = (tls ? "https://localhost:" : "http://127.0.0.1:") + port;
        process = new ProcessBuilder(binary, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        var http = HttpClient.newBuilder();
        if (tls) {
            http.sslContext(trusting(ca));
        }
        var probe = HttpRequest.newBuilder(URI.create(url + "/readyz"))
                .timeout(Duration.ofSeconds(2))
                .build();
        HttpClient client = http.build();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (true) {
            try {
                if (client.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return;
                }
            } catch (IOException notYet) {
                // the server is not listening yet
            }
            if (!process.isAlive() || System.nanoTime() > end) {
                close();
                throw new IllegalStateException(
                        "no server:\n" + Files.readString(dir.resolve("server.log"), StandardCharsets.UTF_8));
            }
            process.waitFor(20, TimeUnit.MILLISECONDS);
        }
    }

    private static javax.net.ssl.SSLContext trusting(Path pem) throws Exception {
        var store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        store.load(null, null);
        try (var in = Files.newInputStream(pem)) {
            store.setCertificateEntry(
                    "ca",
                    java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        var trust =
                javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var context = javax.net.ssl.SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }

    OliviaDbClient client(String key) {
        var b = OliviaDbClient.builder(URI.create(url)).apiKey(key);
        if (ca != null) {
            b.caFile(ca);
        }
        return b.build();
    }

    private static int freePort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** As {@code kill -9}: no goodbye to the clients. */
    void kill() throws InterruptedException {
        process.destroyForcibly().waitFor();
    }

    @Override
    public void close() {
        process.destroy();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
