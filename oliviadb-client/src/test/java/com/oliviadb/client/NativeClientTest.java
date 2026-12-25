// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.DataInputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The native protocol client against a server built from the core (tools/test-server.sh:
 * OLIVIADB_NATIVE_ADDR, OLIVIADB_API_KEY, and the HTTP server for the comparison, with the schema
 * tools/sdk.olv). The rows, given as JSON by {@link NativeClient.Rows#toJson}, must be the HTTP
 * answer to the same read; the typed accessors read the values the fixture wrote.
 */
class NativeClientTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();

    static JsonNode http(String method, String path, JsonNode body) throws Exception {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(System.getenv("OLIVIADB_SERVER_URL") + path))
                .header("authorization", "Token " + System.getenv("OLIVIADB_API_KEY"))
                .header("accept", "application/json");
        if (body != null) {
            r.header("content-type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        } else {
            r.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = HTTP.send(r.build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(resp.statusCode() < 300, resp.statusCode() + " " + resp.body());
        return OliviaDbClient.JSON.readTree(resp.body());
    }

    static ObjectNode fields(Object... kv) {
        ObjectNode f = OliviaDbClient.JSON.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            f.set((String) kv[i], OliviaDbClient.JSON.valueToTree(kv[i + 1]));
        }
        ObjectNode b = OliviaDbClient.JSON.createObjectNode();
        b.set("fields", f);
        return b;
    }

    @Test
    void adminJsonRoutesEncodeTheNativeEnvelope() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5000);
            var requests = new FutureTask<List<byte[]>>(() -> {
                try (var socket = listener.accept()) {
                    socket.setSoTimeout(5000);
                    var in = new DataInputStream(socket.getInputStream());
                    var out = socket.getOutputStream();
                    in.readNBytes(in.readInt()); // HELLO
                    in.readNBytes(in.readInt()); // AUTH
                    out.write(NativeClient.frame(2, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 16, 0, 0, 0}));
                    out.write(NativeClient.frame(4, 1, new byte[] {1, 't', 1, 'p'}));
                    var seen = new ArrayList<byte[]>();
                    for (int i = 0; i < 8; i++) {
                        byte[] request = in.readNBytes(in.readInt());
                        assertEquals(0x10, request[0]);
                        seen.add(Arrays.copyOfRange(request, 6, request.length));
                        byte[] answer = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                        byte[] body = ByteBuffer.allocate(3 + answer.length)
                                .putShort((short) 200)
                                .put((byte) answer.length)
                                .put(answer)
                                .array();
                        out.write(NativeClient.frame(
                                0x13, ByteBuffer.wrap(request, 2, 4).getInt(), body));
                    }
                    return seen;
                }
            });
            var thread = new Thread(requests, "native-admin-wire-test");
            thread.setDaemon(true);
            thread.start();
            String id = "sha256:example";
            try (NativeClient n = NativeClient.connectTcp("127.0.0.1", listener.getLocalPort(), "token", "test")) {
                for (NativeClient.Ack a : List.of(
                        n.layoutGet(id),
                        n.adminLayouts(),
                        n.adminLayouts(id),
                        n.aggEraseSubject("Shelf", "S1"),
                        n.aggEraseSubject("Shelf", "S1", "ae_state"),
                        n.adminReport("stats"),
                        n.adminReport("check"),
                        n.memoryIndexPurge())) {
                    assertEquals(200, a.status);
                    assertTrue(a.body.path("ok").asBoolean());
                }
            }

            var seen = requests.get(5, TimeUnit.SECONDS);
            assertEnvelope(seen.get(0), 10, id, "");
            assertEnvelope(seen.get(1), 11, "", "");
            assertEnvelope(seen.get(2), 11, id, "");
            assertEnvelope(seen.get(3), 12, "", "{\"aggregate\":\"Shelf\",\"subject\":\"S1\"}");
            assertEnvelope(
                    seen.get(4), 12, "", "{\"aggregate\":\"Shelf\",\"subject\":\"S1\",\"request_state\":\"ae_state\"}");
            assertEnvelope(seen.get(5), 13, "", "");
            assertEnvelope(seen.get(6), 14, "", "");
            assertEnvelope(seen.get(7), 15, "", "{}");
        }
    }

    @Test
    void findIsRoute0x15WithByAndKey() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5000);
            var requests = new FutureTask<byte[]>(() -> {
                try (var socket = listener.accept()) {
                    socket.setSoTimeout(5000);
                    var in = new DataInputStream(socket.getInputStream());
                    var out = socket.getOutputStream();
                    in.readNBytes(in.readInt()); // HELLO
                    in.readNBytes(in.readInt()); // AUTH
                    out.write(NativeClient.frame(2, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 16, 0, 0, 0}));
                    out.write(NativeClient.frame(4, 1, new byte[] {1, 't', 1, 'p'}));
                    byte[] request = in.readNBytes(in.readInt());
                    assertEquals(0x10, request[0]);
                    byte[] answer = "{\"index\":\"i\",\"results\":[]}".getBytes(StandardCharsets.UTF_8);
                    byte[] body = ByteBuffer.allocate(3 + answer.length)
                            .putShort((short) 200)
                            .put((byte) answer.length)
                            .put(answer)
                            .array();
                    out.write(NativeClient.frame(
                            0x13, ByteBuffer.wrap(request, 2, 4).getInt(), body));
                    return Arrays.copyOfRange(request, 6, request.length);
                }
            });
            var thread = new Thread(requests, "native-find-wire-test");
            thread.setDaemon(true);
            thread.start();
            try (NativeClient n = NativeClient.connectTcp("127.0.0.1", listener.getLocalPort(), "token", "test")) {
                var a = n.find("Shelf/Book", List.of("isbn"), List.of("a,b"), java.util.Map.of("limit", "5"));
                assertEquals(200, a.status);
                assertEquals("i", a.body.path("index").asText());
                assertThrows(
                        IllegalArgumentException.class,
                        () -> n.find("Shelf", List.of("a", "b"), List.of("1"), java.util.Map.of()));
            }
            var sent = requests.get(5, TimeUnit.SECONDS);
            var out = new java.io.ByteArrayOutputStream();
            out.write(0x15);
            for (String t : new String[] {"Shelf/Book"}) {
                out.write(t.length());
                out.write(t.getBytes(StandardCharsets.UTF_8));
            }
            out.write(3);
            for (String t : new String[] {"by", "isbn", "key", "a%2Cb", "limit", "5"}) {
                out.write(t.length());
                out.write(t.getBytes(StandardCharsets.UTF_8));
            }
            out.write(0);
            assertArrayEquals(out.toByteArray(), sent);
        }
    }

    private static void assertEnvelope(byte[] actual, int route, String path, String json) {
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        byte[] want = ByteBuffer.allocate(4 + p.length + b.length)
                .put((byte) route)
                .put((byte) p.length)
                .put(p)
                .put((byte) 0)
                .put((byte) b.length)
                .put(b)
                .array();
        assertArrayEquals(want, actual);
    }

    /** Over TLS with the server's certificate when the server serves it (test-server.sh). */
    static NativeClient connect() {
        String[] a = System.getenv("OLIVIADB_NATIVE_ADDR").split(":");
        if ("1".equals(System.getenv("OLIVIADB_NATIVE_TLS"))) {
            NativeClient.TlsOptions tls =
                    new NativeClient.TlsOptions().caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_CA_FILE")));
            return NativeClient.connectTls(
                    a[0], Integer.parseInt(a[1]), tls, "token", System.getenv("OLIVIADB_API_KEY"));
        }
        return NativeClient.connectTcp(a[0], Integer.parseInt(a[1]), "token", System.getenv("OLIVIADB_API_KEY"));
    }

    /** A TLS server for one connection, with the wrong certificate and key and the given ALPN list. */
    static javax.net.ssl.SSLServerSocket alpnServer(String... protocols) throws Exception {
        java.nio.file.Path certFile = java.nio.file.Path.of(System.getenv("OLIVIADB_WRONG_CA_FILE"));
        String pem = java.nio.file.Files.readString(java.nio.file.Path.of(System.getenv("OLIVIADB_WRONG_KEY_FILE")));
        byte[] der = java.util.Base64.getMimeDecoder()
                .decode(pem.replaceAll("-----[A-Z ]+-----", "").trim());
        java.security.PrivateKey key = java.security.KeyFactory.getInstance("EC")
                .generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(der));
        java.security.cert.Certificate cert;
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(certFile)) {
            cert = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
        java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry("k", key, new char[0], new java.security.cert.Certificate[] {cert});
        javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, new char[0]);
        javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        javax.net.ssl.SSLServerSocket ss = (javax.net.ssl.SSLServerSocket)
                ctx.getServerSocketFactory().createServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
        javax.net.ssl.SSLParameters p = ss.getSSLParameters();
        p.setApplicationProtocols(protocols);
        ss.setSSLParameters(p);
        Thread t = new Thread(() -> {
            try (java.net.Socket c = ss.accept()) {
                ((javax.net.ssl.SSLSocket) c).startHandshake();
                c.getInputStream().read();
            } catch (java.io.IOException ignored) {
                // the client refused: what the test looks at is the client's error
            }
        });
        t.setDaemon(true);
        t.start();
        return ss;
    }

    /**
     * OliviaDB/oliviadb#296: the TLS handshake is bounded by the timeout the caller gives, not by a
     * fixed 10 seconds. A server that accepts the connection and never answers ends the connect after
     * the timeout, here half a second.
     */
    @Test
    void tlsHandshakeHonoursTheCallersTimeout() throws Exception {
        try (var silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            long start = System.nanoTime();
            OliviaDbException.UnavailableException e = assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> NativeClient.connectTls(
                            "127.0.0.1",
                            silent.getLocalPort(),
                            new NativeClient.TlsOptions(),
                            "token",
                            "k",
                            java.time.Duration.ofMillis(500)));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertTrue(e.getMessage().contains("TLS handshake"), e.getMessage());
            assertTrue(elapsedMs < 4000, "the handshake took " + elapsedMs + " ms for a timeout of 500 ms");
        }
    }

    /**
     * OliviaDB/oliviadb#296: a server that accepts and never answers fails {@code connectTls} near
     * the caller's 2 s timeout (not after a fixed 10 s).
     */
    @Test
    void tlsConnectTwoSecondTimeoutFailsNearTwoSeconds() throws Exception {
        try (var silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var accepted = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var server = new Thread(
                    () -> {
                        try (var peer = silent.accept()) {
                            accepted.countDown();
                            release.await(15, TimeUnit.SECONDS);
                        } catch (Exception ignored) {
                            // the test ended
                        }
                    },
                    "silent-tls-peer");
            server.setDaemon(true);
            server.start();
            try {
                long start = System.nanoTime();
                OliviaDbException.UnavailableException e = assertThrows(
                        OliviaDbException.UnavailableException.class,
                        () -> NativeClient.connectTls(
                                "127.0.0.1",
                                silent.getLocalPort(),
                                new NativeClient.TlsOptions(),
                                "token",
                                "k",
                                java.time.Duration.ofSeconds(2)));
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                assertTrue(accepted.await(1, TimeUnit.SECONDS), "server accepted the connection");
                assertTrue(e.getMessage().contains("TLS handshake"), e.getMessage());
                assertTrue(
                        elapsedMs >= 1800 && elapsedMs < 3500,
                        "expected ~2000 ms for a 2 s timeout, took " + elapsedMs + " ms");
            } finally {
                release.countDown();
            }
        }
    }

    /**
     * OliviaDB/oliviadb#296: the connect timeout bounds the connect and handshake stages together
     * under one deadline, rather than giving each read a fresh timeout.
     */
    @Test
    void connectAndHandshakeShareOneTimeout() throws Exception {
        try (var slow = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var release = new java.util.concurrent.CountDownLatch(1);
            var server = new Thread(
                    () -> {
                        try (var peer = slow.accept()) {
                            var in = new DataInputStream(peer.getInputStream());
                            in.readNBytes(in.readInt()); // HELLO
                            in.readNBytes(in.readInt()); // AUTH
                            // Spend 600 ms before READY, then never send AUTH_OK.
                            release.await(600, TimeUnit.MILLISECONDS);
                            peer.getOutputStream()
                                    .write(NativeClient.frame(
                                            2, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 16, 0, 0, 0}));
                            peer.getOutputStream().flush();
                            release.await(15, TimeUnit.SECONDS);
                        } catch (Exception ignored) {
                            // the test ended
                        }
                    },
                    "slow-handshake-peer");
            server.setDaemon(true);
            server.start();
            try {
                long start = System.nanoTime();
                assertThrows(
                        OliviaDbException.UnavailableException.class,
                        () -> NativeClient.connectTcp(
                                "127.0.0.1", slow.getLocalPort(), "token", "k", java.time.Duration.ofMillis(1000)));
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                assertTrue(
                        elapsedMs >= 900 && elapsedMs < 1350,
                        "connect and handshake took " + elapsedMs + " ms for a combined timeout of 1000 ms");
            } finally {
                release.countDown();
            }
        }
    }

    /** The client offers ALPN oliviadb/1 and refuses a server that selects none (spec section 1). */
    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_WRONG_KEY_FILE", matches = ".+")
    void alpnOliviadb1IsRequired() throws Exception {
        NativeClient.TlsOptions tls =
                new NativeClient.TlsOptions().caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_WRONG_CA_FILE")));
        try (javax.net.ssl.SSLServerSocket none = alpnServer()) {
            OliviaDbException.UnavailableException e = assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> NativeClient.connectTls("localhost", none.getLocalPort(), tls, "token", "k"));
            assertTrue(e.getMessage().contains("ALPN"), e.getMessage());
        }
        // A server that takes only oliviadb/1: the handshake succeeds, then it closes.
        try (javax.net.ssl.SSLServerSocket ok = alpnServer("oliviadb/1")) {
            RuntimeException e = assertThrows(
                    RuntimeException.class,
                    () -> NativeClient.connectTls("localhost", ok.getLocalPort(), tls, "token", "k"));
            assertFalse(
                    e.getMessage() != null
                            && (e.getMessage().contains("ALPN")
                                    || e.getMessage().contains("TLS handshake")),
                    String.valueOf(e.getMessage()));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void tlsHandshakeChecksTheChainAndTheName() {
        String[] a = System.getenv("OLIVIADB_NATIVE_ADDR").split(":");
        String key = System.getenv("OLIVIADB_API_KEY");
        java.nio.file.Path ca = java.nio.file.Path.of(System.getenv("OLIVIADB_CA_FILE"));
        try (NativeClient n = connect()) {
            assertTrue(n != null);
        }
        // A CA that did not sign the server's certificate: the handshake fails.
        NativeClient.TlsOptions wrong =
                new NativeClient.TlsOptions().caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_WRONG_CA_FILE")));
        OliviaDbException.UnavailableException e = assertThrows(
                OliviaDbException.UnavailableException.class,
                () -> NativeClient.connectTls(a[0], Integer.parseInt(a[1]), wrong, "token", key));
        assertTrue(e.getMessage().contains("TLS handshake"), e.getMessage());
        // The right CA, another name than the certificate's: refused.
        NativeClient.TlsOptions other = new NativeClient.TlsOptions().caFile(ca).serverName("other.example");
        e = assertThrows(
                OliviaDbException.UnavailableException.class,
                () -> NativeClient.connectTls(a[0], Integer.parseInt(a[1]), other, "token", key));
        assertTrue(e.getMessage().contains("TLS handshake"), e.getMessage());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    void aTreeReadThatEachCutsIsTheHttpAnswerWithItsNext() throws Exception {
        // Core issue 84: the last ROWS frame sets flag bit 5 and carries the cut listings
        // (spec native-protocol.md section 6); a client that did not read it failed with P13.
        try (NativeClient n = connect()) {
            String shelf = "Shelf/c" + ProcessHandle.current().pid();
            http("POST", "/v1/aggregates/" + shelf, fields("label", "Cut shelf", "count", 1));
            for (int i = 1; i <= 3; i++) {
                http("POST", "/v1/aggregates/" + shelf + "/Log", fields("note", "note " + i));
            }
            // The ISBN is unique over the whole server (index book_by_isbn): not "1", which other tests use.
            String book = "c" + ProcessHandle.current().pid();
            http("POST", "/v1/aggregates/" + shelf + "/Book/" + book, fields("title", "Book", "price", "1.00"));
            NativeClient.Rows rows = n.get(shelf, Map.of("tree", "true", "each", "2"));
            JsonNode viaHttp = http("GET", "/v1/aggregates/" + shelf + "?tree=true&each=2", null);
            assertEquals(Set.of(shelf + "/Log"), rows.cuts.keySet());
            assertEquals(viaHttp.path("next"), rows.toJson(false).path("next"));
            assertEquals(viaHttp, rows.toJson(false));
            // Two notes only: the third is behind the cut, the book is not cut.
            assertEquals(2, rows.toJson(false).path("children").path("Log").size());
            // No cut: the bit is clear and there is no next.
            NativeClient.Rows whole = n.get(shelf, Map.of("tree", "true", "each", "3"));
            assertTrue(whole.cuts.isEmpty());
            assertTrue(whole.toJson(false).path("next").isMissingNode());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    void rowsAreTheHttpAnswerAndFieldsReadWithoutJson() throws Exception {
        try (NativeClient n = connect()) {
            String s = "j" + ProcessHandle.current().pid();
            String shelf = "Shelf/" + s;
            http("POST", "/v1/aggregates/" + shelf, fields("label", "Native  shelf", "count", 3));
            http("POST", "/v1/aggregates/" + shelf + "/Book/1" + s, fields("title", "Book 1" + s, "price", "12.50"));
            http("POST", "/v1/aggregates/" + shelf + "/Book/2" + s, fields("title", "Book 2" + s, "price", "-0.07"));
            http("POST", "/v1/aggregates/" + shelf + "/Log", fields("note", "first note"));
            // A tree read: the rows are the HTTP answer.
            NativeClient.Rows rows = n.get(shelf, Map.of("tree", "true"));
            assertEquals(http("GET", "/v1/aggregates/" + shelf + "?tree=true", null), rows.toJson(false));
            // Typed accessors, from the frame's bytes.
            List<BigDecimal> prices = new ArrayList<>();
            for (NativeClient.Node node : rows.nodes()) {
                NativeClient.Desc d = node.desc();
                switch (d.typeName()) {
                    case "Shelf":
                        assertEquals("Native  shelf", node.str(d.field("label")));
                        assertEquals(BigInteger.valueOf(3), node.integer(d.field("count")));
                        assertEquals(0, node.depth);
                        assertEquals(s, node.segment());
                        break;
                    case "Book":
                        prices.add(node.decimal(d.field("price")));
                        break;
                    case "Log":
                        assertEquals("first note", node.str(d.field("note")));
                        break;
                    default:
                        fail("type " + d.typeName());
                }
            }
            assertEquals(List.of(new BigDecimal("12.50"), new BigDecimal("-0.07")), prices);
            // A listing page with its next page, and the listing as the HTTP answer.
            NativeClient.Rows p1 = n.get(shelf + "/Book", Map.of("limit", "1"));
            assertEquals(http("GET", "/v1/aggregates/" + shelf + "/Book?limit=1", null), p1.toJson(true));
            assertEquals(1, p1.nodes().size());
            NativeClient.Rows p2 = n.get(shelf + "/Book", Map.of("limit", "1", "after", p1.next));
            assertEquals("2" + s, p2.nodes().get(0).segment());
            // Many requests at once from several threads on one connection.
            ExecutorService ex = Executors.newFixedThreadPool(8);
            List<Future<Integer>> fs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                fs.add(ex.submit(() -> {
                    int c = 0;
                    for (int i = 0; i < 20; i++) {
                        c += n.get(shelf, Map.of()).nodes().size();
                    }
                    return c;
                }));
            }
            int total = 0;
            for (Future<Integer> f : fs) {
                total += f.get();
            }
            ex.shutdown();
            assertEquals(160, total);
            // An error: the HTTP status.
            OliviaDbException e = assertThrows(OliviaDbException.class, () -> n.get("Shelf/does-not-exist", Map.of()));
            assertEquals(404, e.status());
            // A lookup: the record's root node and the indexed node's path.
            NativeClient.Node root =
                    n.lookup("book_by_isbn", Map.of("key", "1" + s)).nodes().get(0);
            assertEquals("Shelf", root.desc().typeName());
            assertEquals(shelf + "/Book/1" + s, root.hit);
            // A write over the native protocol (acknowledged in JSON), read back.
            NativeClient.Ack w = n.write("POST", shelf + "/Book/3" + s, fields("title", "Third", "price", "1"));
            assertEquals(201, w.status);
            assertEquals(3, n.get(shelf + "/Book", Map.of()).nodes().size());
        }
    }

    /**
     * spec/schema.md 6.2: under txn scope cross (profile sdk of tools/sdk.olv) one txn writes two
     * shelves, all or none; the typed layer's {@code Db.txn} sends exactly this.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    void oneTransactionWritesTwoRecords() throws Exception {
        try (NativeClient n = connect()) {
            long pid = ProcessHandle.current().pid();
            String a = "Shelf/x" + pid;
            String b = "Shelf/y" + pid;
            for (String s : List.of(a, b)) {
                http("POST", "/v1/aggregates/" + s, fields("label", "Cross", "count", 1));
            }
            NativeClient.Ack w = n.txn(OliviaDbClient.JSON.readTree("{\"ops\": ["
                    + "{\"op\": \"update\", \"path\": \"" + a + "\", \"add\": {\"count\": -1}},"
                    + "{\"op\": \"update\", \"path\": \"" + b + "\", \"add\": {\"count\": 1}}]}"));
            assertEquals(200, w.status);
            assertEquals(
                    0,
                    http("GET", "/v1/aggregates/" + a, null)
                            .path("fields")
                            .path("count")
                            .asInt());
            assertEquals(
                    2,
                    http("GET", "/v1/aggregates/" + b, null)
                            .path("fields")
                            .path("count")
                            .asInt());
            // The second shelf has no such book (404): the first shelf is not changed either.
            var bad = OliviaDbClient.JSON.readTree("{\"ops\": ["
                    + "{\"op\": \"update\", \"path\": \"" + a + "\", \"add\": {\"count\": 5}},"
                    + "{\"op\": \"update\", \"path\": \"" + b
                    + "/Book/0000000000000\", \"fields\": {\"price\": \"1\"}}]}");
            OliviaDbException e = assertThrows(OliviaDbException.class, () -> n.txn(bad));
            assertEquals(404, e.status());
            assertEquals(
                    0,
                    http("GET", "/v1/aggregates/" + a, null)
                            .path("fields")
                            .path("count")
                            .asInt());
        }
    }

    /** Spec native-protocol.md section 6.3: fixed strings arrive trimmed; the rest follows them. */
    @Test
    void trimmedFixedStringsReadAsTheirText() {
        NativeClient.Type str = NativeClient.parseType("string(6)");
        NativeClient.Type i32 = NativeClient.parseType("int32");
        NativeClient.Type txt = NativeClient.parseType("text");
        List<NativeClient.Field> fs = List.of(
                new NativeClient.Field(1, "a", str, false, 0, 6, 0, 1, null, null),
                new NativeClient.Field(2, "b", i32, false, 6, 4, 0, 1, null, null),
                new NativeClient.Field(3, "c", str, false, 10, 6, 0, 0, null, null),
                new NativeClient.Field(4, "d", txt, true, 0, 0, 0, 1, null, null));
        NativeClient.Desc d = new NativeClient.Desc("", "A", 0, false, List.of(), 16, fs, List.of(), Map.of());
        // "ab" (stored "ab    "), the int -2, a hidden string (length 0), the text "xyz".
        byte[] data = {2, 'a', 'b', (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFE, 0, 3, 'x', 'y', 'z'};
        int[][] trim = NativeClient.trimmed(d, data, 0, data.length);
        NativeClient.Node n =
                new NativeClient.Node(d, 0, data, 0, 0, 0, data.length, trim, List.of(), null, null, null, null);
        assertEquals("ab", n.str(fs.get(0)));
        assertEquals(BigInteger.valueOf(-2), n.integer(fs.get(1)));
        assertNull(n.str(fs.get(2)));
        assertEquals("xyz", n.str(fs.get(3)));
        // P13: a length above n, a value cut inside the fixed area.
        assertThrows(
                NativeClient.NativeProtocolException.class, () -> NativeClient.trimmed(d, new byte[] {7, 'a'}, 0, 2));
        assertThrows(
                NativeClient.NativeProtocolException.class,
                () -> NativeClient.trimmed(d, new byte[] {2, 'a', 'b', 0, 0}, 0, 5));
    }
}
