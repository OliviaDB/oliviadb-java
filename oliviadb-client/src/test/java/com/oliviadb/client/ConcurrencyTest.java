// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Path;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * What the Javadoc of {@link NativeClient}, {@link OliviaDbClient} and {@link Db} promises about
 * threads and lifecycle.
 *
 * <p>Against an in-process server that speaks the handshake of spec {@code native-protocol.md}
 * section 3 (HELLO and AUTH, then READY and AUTH_OK) and answers each REQUEST with a JSON frame:
 * a quiet connection sends PING (section 3, "Clients send PING to keep a quiet connection
 * open"), close ends it for every caller, and a request on a connection the server closed fails
 * at once. Against the live server (tools/test-server.sh): many threads on one client run
 * transactions and reads at the same time on records of their own, and every answer is the one
 * for that thread's request. Every wait is bounded.
 */
class ConcurrencyTest {
    static final int THREADS = 8;
    static final int ROUNDS = 25;
    static final long LIMIT_S = 10;

    // ---- an in-process server ----

    static byte[] frame(int op, int stream, byte[] body) {
        return ByteBuffer.allocate(10 + body.length)
                .putInt(6 + body.length)
                .put((byte) op)
                .put((byte) 0)
                .putInt(stream)
                .put(body)
                .array();
    }

    /** {op, stream} of a frame the server read, or null at the client's end of file. */
    static int[] readFrame(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        byte[] f = new byte[len];
        in.readFully(f);
        return new int[] {f[0] & 0xFF, ByteBuffer.wrap(f, 2, 4).getInt()};
    }

    /** A server for one connection; what it sees goes to the queue: "request", "ping", "eof". */
    static int server(boolean closeAtOnce, BlockingQueue<String> seen) throws IOException {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ss;
                    Socket s = ss.accept()) {
                s.setSoTimeout(30_000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                readFrame(in); // HELLO
                readFrame(in); // AUTH
                // READY: version 1, server name, max_frame, no options; AUTH_OK: tenant, principal.
                out.write(frame(0x02, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0, 0}));
                out.write(frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                if (closeAtOnce) {
                    s.close();
                    seen.add("eof");
                    return;
                }
                while (true) {
                    int[] f = readFrame(in);
                    if (f == null) {
                        seen.add("eof");
                        return;
                    }
                    if (f[0] == 0x10) {
                        seen.add("request");
                        byte[] json = "{\"ok\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        ByteBuffer b = ByteBuffer.allocate(3 + json.length)
                                .putShort((short) 200)
                                .put((byte) json.length)
                                .put(json);
                        out.write(frame(0x13, f[1], b.array()));
                        out.flush();
                    } else if (f[0] == 0x21) {
                        seen.add("ping");
                    }
                }
            } catch (IOException e) {
                seen.add("error " + e.getMessage());
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    static String next(BlockingQueue<String> seen) throws InterruptedException {
        String s = seen.poll(LIMIT_S, TimeUnit.SECONDS);
        assertNotNull(s, "the server saw nothing within " + LIMIT_S + " s");
        return s;
    }

    static ObjectNode empty() {
        return OliviaDbClient.JSON.createObjectNode();
    }

    @Test
    void aQuietConnectionSendsPing() throws Exception {
        BlockingQueue<String> seen = new LinkedBlockingQueue<>();
        int port = server(false, seen);
        try (NativeClient n = NativeClient.connectTcp("127.0.0.1", port, "token", "k")) {
            n.keepalive(Duration.ofMillis(50));
            assertEquals("ping", next(seen));
        }
        assertEquals("eof", next(seen));
    }

    @Test
    void closeEndsTheConnectionForEveryCaller() throws Exception {
        BlockingQueue<String> seen = new LinkedBlockingQueue<>();
        int port = server(false, seen);
        NativeClient n =
                NativeClient.connectTcp("127.0.0.1", port, "token", "k").keepalive(null);
        assertEquals(200, n.write("POST", "Shelf/x", empty()).status);
        assertEquals("request", next(seen));
        n.close();
        assertEquals("eof", next(seen));
        assertTrue(n.isClosed());
        OliviaDbException e =
                assertThrows(OliviaDbException.UnavailableException.class, () -> n.write("POST", "Shelf/x", empty()));
        assertTrue(e.getMessage().contains("closed by the client"), e.getMessage());
    }

    // EOF can race the transition from the handshake to the background reader.
    @RepeatedTest(16)
    void aRequestOnAConnectionTheServerClosedFails() throws Exception {
        BlockingQueue<String> seen = new LinkedBlockingQueue<>();
        int port = server(true, seen);
        NativeClient n = NativeClient.connectTcp("127.0.0.1", port, "token", "k");
        assertEquals("eof", next(seen));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_S);
        while (!n.isClosed()) {
            assertTrue(System.nanoTime() < deadline, "the client did not notice the closed connection");
            Thread.onSpinWait();
        }
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            Future<?> f = ex.submit(() -> n.write("POST", "Shelf/x", empty()));
            java.util.concurrent.ExecutionException e =
                    assertThrows(java.util.concurrent.ExecutionException.class, () -> f.get(LIMIT_S, TimeUnit.SECONDS));
            assertInstanceOf(OliviaDbException.UnavailableException.class, e.getCause());
        } finally {
            ex.shutdownNow();
        }
    }

    // ---- many threads on one client, against the live server ----

    static String runTag() {
        return Long.toHexString((System.nanoTime() ^ ProcessHandle.current().pid()) & 0xffffffffL);
    }

    static ObjectNode json(String text) {
        try {
            return (ObjectNode) OliviaDbClient.JSON.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void inThreads(Worker w) throws Exception {
        ExecutorService ex = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                int tt = t;
                fs.add(ex.submit(() -> {
                    for (int r = 0; r < ROUNDS; r++) {
                        w.run(tt, r);
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                f.get(120, TimeUnit.SECONDS);
            }
        } finally {
            ex.shutdownNow();
        }
    }

    interface Worker {
        void run(int thread, int round) throws Exception;
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    void oneNativeClientServesManyThreads() throws Exception {
        String run = runTag();
        try (NativeClient n = NativeClientTest.connect()) {
            Db db = new Db(n);
            inThreads((t, r) -> {
                String id = String.format("%sn%x%02d", run, t, r);
                String label = "t" + t + " r" + r;
                String isbn = id + "b";
                NativeClient.Ack a = n.txn(json("{\"ops\": [{\"op\": \"insert\", \"path\": \"Shelf/" + id
                        + "\", \"fields\": {\"label\": \"" + label + "\", \"count\": " + r + "}},"
                        + " {\"op\": \"insert\", \"path\": \"Shelf/" + id + "/Book/" + isbn
                        + "\", \"fields\": {\"title\": \"" + label + "\", \"price\": \"1.00\"}}]}"));
                assertEquals(200, a.status, a.body.toString());
                JsonNode tree = n.get("Shelf/" + id, Map.of("tree", "true")).toJson(false);
                assertEquals(label, tree.path("fields").path("label").asText(), tree.toString());
                assertEquals(
                        label,
                        tree.path("children")
                                .path("Book")
                                .path(0)
                                .path("fields")
                                .path("title")
                                .asText(),
                        tree.toString());
                com.oliviadb.client.dsl.Node node =
                        db.getUntyped(Path.root("Shelf").key(id)).send();
                assertEquals(label, node.fields().path("label").asText());
                assertEquals(r, node.fields().path("count").asInt());
                NativeClient.Rows l = n.lookup("book_by_isbn", Map.of("key", isbn));
                assertEquals(id, l.nodes().get(0).segment());
            });
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void oneHttpClientServesManyThreads() throws Exception {
        String run = runTag();
        OliviaDbClient c = OliviaDbClientTest.client(System.getenv("OLIVIADB_API_KEY"));
        Db db = new Db(c);
        inThreads((t, r) -> {
            String id = String.format("%sh%x%02d", run, t, r);
            String label = "t" + t + " r" + r;
            c.request(
                    "POST",
                    "/v1/txn",
                    json("{\"ops\": [{\"op\": \"insert\", \"path\": \"Shelf/" + id + "\", \"fields\": {\"label\": \""
                            + label + "\", \"count\": " + r + "}}, {\"op\": \"insert\", \"path\": \"Shelf/" + id
                            + "/Log\", \"fields\": {\"note\": \"" + label + "\"}}]}"));
            JsonNode tree = c.request("GET", "/v1/aggregates/Shelf/" + id + "?tree=true", null);
            assertEquals(label, tree.path("fields").path("label").asText(), tree.toString());
            assertEquals(
                    label,
                    tree.path("children")
                            .path("Log")
                            .path(0)
                            .path("fields")
                            .path("note")
                            .asText(),
                    tree.toString());
            com.oliviadb.client.dsl.Node node =
                    db.getUntyped(Path.root("Shelf").key(id)).send();
            assertEquals(r, node.fields().path("count").asInt());
        });
    }
}
