// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * An {@code oliviadb-server} process in its ephemeral mode, for tests on a machine without Docker
 * or where the Docker daemon is the slow part: the store is a temporary directory (nothing is
 * synced), the server starts in a fraction of a second, and {@link #close()} stops it and removes the
 * directory. It has the connection side of {@link OliviaDbContainer} ({@link #httpUri()}, {@link
 * #nativePort()}, {@link #caFile()}, {@link #http()}, {@link #connect()}, {@link #key()}) for one
 * tenant ({@code test}) and one principal. The server binary is the one the builder is given, or
 * the file named by the environment variable {@code OLIVIADB_SERVER_BIN}; it needs {@code
 * openssl} on the path to make the test certificate (OliviaDB/oliviadb#119).
 *
 * <p>Minimal lifecycle with {@code try}-with-resources:
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.testcontainers.OliviaDbServer;
 * try (OliviaDbServer srv = OliviaDbServer.builder().principal("tester").start()) {
 *     try (OliviaDbClient http = srv.http()) {
 *         System.out.println(srv.httpUri() + " " + (http != null));
 *     }
 * }
 * }
 *
 * <pre>{@code
 * try (OliviaDbServer s = OliviaDbServer.builder().name("ledger-it-1").ports(21100, 21200)
 *         .schema(Path.of("bank.olv")).start()) {
 *     OliviaDbClient client = s.http();
 * }
 * }</pre>
 */
public final class OliviaDbServer implements AutoCloseable {
    /** The principal of the key {@link #key()}. */
    public static final String PRINCIPAL = "tester";

    private final Process process;
    private final Path dir;
    private final int httpPort;
    private final int nativePort;
    private final String key;

    private OliviaDbServer(Process process, Path dir, int httpPort, int nativePort, String key) {
        this.process = process;
        this.dir = dir;
        this.httpPort = httpPort;
        this.nativePort = nativePort;
        this.key = key;
    }

    /**
     * Creates a new builder for an ephemeral {@link OliviaDbServer} process.
     *
     * {@snippet :
     * import com.oliviadb.client.OliviaDbClient;
     * import com.oliviadb.testcontainers.OliviaDbServer;
     * try (OliviaDbServer srv = OliviaDbServer.builder().name("demo").start();
     *         OliviaDbClient client = srv.http()) {
     *     System.out.println(srv.httpUri());
     * }
     * }
     */
    public static Builder builder() {
        return new Builder();
    }

    /** The settings of a server; {@link #start()} runs it. */
    public static final class Builder {
        private Path binary;
        private Path schema;
        private String name = "oliviadb-test";
        private int from = 20000;
        private int to = 29999;
        private java.util.List<String> scopes = java.util.List.of("read", "write");
        private java.time.Duration readyTimeout = java.time.Duration.ofSeconds(20);
        private String principal = PRINCIPAL;

        /** The principal of the key: for a typed schema, the service its profile is written for (default {@link #PRINCIPAL}). */
        public Builder principal(String principal) {
            this.principal = java.util.Objects.requireNonNull(principal, "principal");
            return this;
        }

        /** The scopes of the key: {@code read}, {@code write}, {@code admin} (default {@code read}, {@code write}). */
        public Builder scopes(String... scopes) {
            this.scopes = java.util.List.of(scopes);
            return this;
        }

        /** How long {@link #start()} waits for both ports (default 20 seconds). */
        public Builder readyTimeout(java.time.Duration timeout) {
            this.readyTimeout = java.util.Objects.requireNonNull(timeout, "timeout");
            return this;
        }

        /** The configuration file: the ephemeral store, one key (as a digest) of the tenant {@code test}. */
        String config(int http, int nat, String key) {
            StringBuilder c = new StringBuilder("{\"listen\":\"127.0.0.1:" + http + "\",\"dir\":\":memory:\","
                    + "\"ephemeral\":true,\"native_listen\":\"127.0.0.1:" + nat + "\","
                    + "\"tls\":{\"cert\":\"server.pem\",\"key\":\"server.key\"},");
            if (schema != null) {
                c.append("\"schema\":\"schema.olv\",");
            }
            c.append("\"api_keys\":[{\"sha256\":\"")
                    .append(sha256(key))
                    .append("\",\"tenant\":\"test\",")
                    .append("\"principal\":\"" + principal + "\",\"scopes\":[")
                    .append(String.join(
                            ",", scopes.stream().map(x -> "\"" + x + "\"").toList()))
                    .append("],\"attrs\":{}}]}");
            return c.toString();
        }

        /** The {@code oliviadb-server} file (default: {@code OLIVIADB_SERVER_BIN}). */
        public Builder binary(Path binary) {
            this.binary = binary;
            return this;
        }

        /** The schema file the server loads. */
        public Builder schema(Path olv) {
            this.schema = olv;
            return this;
        }

        /** Names the temporary directory and the process's log, for a CI that tells its servers apart. */
        public Builder name(String name) {
            this.name = name;
            return this;
        }

        /** The two ports (HTTP, native) are chosen free from {@code from} to {@code to}, both inclusive-exclusive. */
        public Builder ports(int from, int to) {
            if (from >= to) {
                throw new IllegalArgumentException("ports(" + from + ", " + to + "): from must be below to");
            }
            this.from = from;
            this.to = to;
            return this;
        }

        /** Generates a self-signed certificate, starts the ephemeral server process, and waits until ready. */
        public OliviaDbServer start() {
            // A port can be taken between its choice here and the server's bind: then other ports, three
            // times in all. A range of two ports leaves no other choice.
            for (int attempt = 1; ; attempt++) {
                try {
                    return launch();
                } catch (IllegalStateException e) {
                    if (!e.getMessage().contains("Address already in use")) {
                        throw e;
                    }
                    if (to - from == 2) {
                        throw new IllegalStateException(
                                "OliviaDbServer: a port of the range ports(" + from + ", " + to
                                        + ") you gave is in use: " + e.getMessage(),
                                e);
                    }
                    if (attempt == 3) {
                        throw e;
                    }
                }
            }
        }

        private OliviaDbServer launch() {
            Path bin = binary != null ? binary : envBinary();
            Path dir = null;
            Process p = null;
            try {
                dir = Files.createTempDirectory(name + "-");
                int http = freePort(from, to, -1);
                int nat = freePort(from, to, http);
                byte[] b = new byte[18];
                new SecureRandom().nextBytes(b);
                String key = "olv-test-" + HexFormat.of().formatHex(b);
                run(
                        dir,
                        "openssl",
                        "req",
                        "-x509",
                        "-newkey",
                        "ec",
                        "-pkeyopt",
                        "ec_paramgen_curve:P-256",
                        "-nodes",
                        "-days",
                        "2",
                        "-subj",
                        "/CN=localhost",
                        "-addext",
                        "subjectAltName=DNS:localhost,IP:127.0.0.1",
                        "-addext",
                        "basicConstraints=critical,CA:FALSE",
                        "-keyout",
                        "server.key",
                        "-out",
                        "server.pem");
                if (schema != null) {
                    Files.copy(schema, dir.resolve("schema.olv"));
                }
                String c = config(http, nat, key);
                Files.writeString(dir.resolve("config.json"), c);
                p = new ProcessBuilder(bin.toString(), "--config", "config.json")
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(dir.resolve("server.log").toFile())
                        .start();
                waitFor(p, dir, http, nat, readyTimeout);
                return new OliviaDbServer(p, dir, http, nat, key);
            } catch (IOException e) {
                stop(p, dir);
                throw new UncheckedIOException("OliviaDbServer: " + e.getMessage(), e);
            } catch (RuntimeException e) {
                stop(p, dir);
                throw e;
            }
        }
    }

    private static Path envBinary() {
        String v = System.getenv("OLIVIADB_SERVER_BIN");
        if (v == null || v.isBlank()) {
            throw new IllegalStateException(
                    "OliviaDbServer: give the oliviadb-server file with binary(..) or OLIVIADB_SERVER_BIN");
        }
        return Path.of(v);
    }

    private static void run(Path dir, String... cmd) throws IOException {
        Process p = new ProcessBuilder(cmd)
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
                p.destroyForcibly();
                throw new IOException(cmd[0] + " did not finish successfully");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(cmd[0] + " was interrupted", e);
        }
    }

    private static void waitFor(Process p, Path dir, int http, int nat, java.time.Duration timeout) throws IOException {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end) {
            if (!p.isAlive()) {
                throw new IllegalStateException(
                        "OliviaDbServer: the server ended with " + p.exitValue() + ":\n" + log(dir));
            }
            // The server's own line too: an open port may be another process's, ours not yet ended.
            if (log(dir).contains("listening on 127.0.0.1:" + http + " ") && open(http) && open(nat)) {
                if (!log(dir).contains("EPHEMERAL mode")) {
                    throw new IllegalStateException(
                            "OliviaDbServer: the server did not start in its ephemeral mode (it needs OliviaDB 0.6.0 or newer):\n"
                                    + log(dir));
                }
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while the server started", e);
            }
        }
        throw new IllegalStateException(
                "OliviaDbServer: not listening after " + timeout.toMillis() / 1000.0 + " s:\n" + log(dir));
    }

    private static boolean open(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String log(Path dir) {
        try {
            return Files.readString(dir.resolve("server.log"));
        } catch (IOException e) {
            return "(no log)";
        }
    }

    private static int freePort(int from, int to, int not) {
        for (int i = 0; i < 200; i++) {
            int p = ThreadLocalRandom.current().nextInt(from, to);
            if (p == not) {
                continue;
            }
            try (ServerSocket a = new ServerSocket(p, 1, InetAddress.getByName("127.0.0.1"))) {
                return p;
            } catch (IOException e) {
                // taken: try another
            }
        }
        throw new IllegalStateException("no free port in " + from + "-" + to);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The base URL of the network API. */
    public URI httpUri() {
        return URI.create("https://localhost:" + httpPort);
    }

    /** Returns the TCP port of the ephemeral server's native TLS listener. */
    public int nativePort() {
        return nativePort;
    }

    /** Returns the hostname ({@code "localhost"}) of the native TLS listener. */
    public String nativeHost() {
        return "localhost";
    }

    /** The server's certificate (PEM), the trust anchor of {@link #http()} and {@link #connect()}. */
    public Path caFile() {
        return dir.resolve("server.pem");
    }

    /** The API key of {@link #PRINCIPAL}. */
    public String key() {
        return key;
    }

    /** An HTTP client for the server's principal. */
    public OliviaDbClient http() {
        return OliviaDbClient.builder(httpUri()).apiKey(key).caFile(caFile()).build();
    }

    /** A native-protocol client for the server's principal. Close it with the test. */
    public NativeClient connect() {
        return NativeClient.connectTls(
                nativeHost(), nativePort, new NativeClient.TlsOptions().caFile(caFile()), "token", key);
    }

    /** Stops the server and removes its directory. */
    @Override
    public void close() {
        stop(process, dir);
    }

    private static void stop(Process p, Path dir) {
        if (p != null) {
            p.destroy();
            try {
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    p.waitFor(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
        if (dir != null) {
            try (Stream<Path> files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            } catch (IOException e) {
                // a leftover temporary directory is not a test failure
            }
        }
    }
}
