// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * What the native client does when the server answers with an error, does not answer, or closes
 * the connection (issues 41, 44). An in-process server that speaks the handshake of spec
 * {@code native-protocol.md} section 3 and answers each REQUEST as its {@code Mode} says.
 */
class NativeFailuresTest {
    enum Mode {
        /** A JSON frame with status 409 (the HTTP route's answer, not an ERROR frame). */
        JSON_409,
        /** An ERROR frame, status 404. */
        ERROR_404,
        /** Reads the request and says nothing. */
        SILENT,
        /** Ends an empty change stream. */
        END,
        /** Reads the request and closes the connection. */
        CLOSE
    }

    static byte[] frame(int op, int stream, byte[] body) {
        return ByteBuffer.allocate(10 + body.length)
                .putInt(6 + body.length)
                .put((byte) op)
                .put((byte) 0)
                .putInt(stream)
                .put(body)
                .array();
    }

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

    /** One connection; {@code requests} counts the REQUEST frames it got. */
    static int server(Mode mode, AtomicInteger requests) throws IOException {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (ss;
                    Socket s = ss.accept()) {
                s.setSoTimeout(30_000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                readFrame(in);
                readFrame(in);
                out.write(frame(0x02, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0, 0}));
                out.write(frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                while (true) {
                    int[] f = readFrame(in);
                    if (f == null) {
                        return;
                    }
                    if (f[0] != 0x10) {
                        continue;
                    }
                    requests.incrementAndGet();
                    switch (mode) {
                        case JSON_409 -> out.write(frame(0x13, f[1], status(409, "conflict", "exists")));
                        case ERROR_404 -> out.write(frame(0x14, f[1], status(404, "not-found", "no such node")));
                        case SILENT -> {}
                        case END -> out.write(frame(0x16, f[1], new byte[0]));
                        case CLOSE -> {
                            s.close();
                            return;
                        }
                        default -> throw new IllegalStateException();
                    }
                    out.flush();
                }
            } catch (IOException e) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    /** {status u16}{json lp}: a JSON frame's body, which an ERROR frame shares. */
    static byte[] status(int st, String type, String detail) {
        byte[] j = ("{\"status\":" + st + ",\"type\":\"" + type + "\",\"detail\":\"" + detail + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(3 + j.length)
                .putShort((short) st)
                .put((byte) j.length)
                .put(j)
                .array();
    }

    static NativeClient connect(Mode m, AtomicInteger n) throws IOException {
        return NativeClient.connectTcp("127.0.0.1", server(m, n), "token", "k").keepalive(null);
    }

    @Test
    void aJsonFrameWithAnErrorStatusThrowsInsteadOfGivingAnAck() throws Exception {
        try (NativeClient c = connect(Mode.JSON_409, new AtomicInteger())) {
            OliviaDbException e = assertThrows(
                    OliviaDbException.ConflictException.class,
                    () -> c.write("POST", "Shelf/x", ConcurrencyTest.empty()));
            assertEquals(409, e.status());
        }
    }

    @Test
    void anErrorFrameThrowsTheSameWay() throws Exception {
        try (NativeClient c = connect(Mode.ERROR_404, new AtomicInteger())) {
            assertThrows(
                    OliviaDbException.NotFoundException.class,
                    () -> c.write("PATCH", "Shelf/x", ConcurrencyTest.empty()));
        }
    }

    @Test
    void aWriteThatGetsNoAnswerEndsAsOutcomeUnknown() throws Exception {
        AtomicInteger n = new AtomicInteger();
        try (NativeClient c = connect(Mode.SILENT, n).timeout(Duration.ofMillis(300))) {
            long t0 = System.nanoTime();
            OliviaDbException e = assertThrows(
                    OliviaDbException.OutcomeUnknownException.class,
                    () -> c.write("POST", "Shelf/x", ConcurrencyTest.empty()));
            assertEquals(504, e.status());
            assertTrue(e.getMessage().contains("300 ms"), e.getMessage());
            assertTrue(System.nanoTime() - t0 < Duration.ofSeconds(5).toNanos(), "waited far too long");
            assertEquals(1, n.get(), "sent once, never again");
        }
    }

    @Test
    void aReadThatGetsNoAnswerIsUnavailableAndAPerCallTimeoutWins() throws Exception {
        try (NativeClient c = connect(Mode.SILENT, new AtomicInteger()).timeout(Duration.ofSeconds(60))) {
            long t0 = System.nanoTime();
            assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> c.withTimeout(Duration.ofMillis(200), () -> c.get("Shelf/x", Map.of())));
            assertTrue(System.nanoTime() - t0 < Duration.ofSeconds(5).toNanos(), "the call's timeout was not used");
        }
    }

    @Test
    void changesAreAnIterableAndSequentialStream() throws Exception {
        try (NativeClient c = connect(Mode.END, new AtomicInteger())) {
            var feed = c.changes(java.util.List.of("Shelf/x"), "start");
            assertSame(feed, feed.iterator());
            try (var view = feed.asStream()) {
                assertFalse(view.isParallel());
                assertEquals(0L, view.count());
            }
        }
    }

    /** OliviaDB/oliviadb#99: the typed stream of {@code Db.watch(..).stream()} is an iterator too. */
    @Test
    void aTypedChangeStreamIsItsOwnIteratorAndEndsWithTheStream() throws Exception {
        var w = new com.oliviadb.client.dsl.CanWatch<Object>() {
            @Override
            public com.oliviadb.client.dsl.Path path() {
                return com.oliviadb.client.dsl.Path.of("Shelf/x");
            }

            @Override
            public Map<String, com.oliviadb.client.dsl.ModelType<?>> watchTypes() {
                return Map.of();
            }
        };
        try (NativeClient c = connect(Mode.END, new AtomicInteger())) {
            var stream = new com.oliviadb.client.dsl.NativeDb(c).watch(w).from("start").stream();
            assertSame(stream, stream.iterator());
            assertFalse(stream.hasNext());
            assertThrows(java.util.NoSuchElementException.class, stream::next);
            try (var view = stream.asStream()) {
                assertEquals(0L, view.count());
            }
            stream.close();
            stream.close();
        }
    }

    @Test
    void aConnectionLostWhileAWriteWaitsIsOutcomeUnknown() throws Exception {
        try (NativeClient c = connect(Mode.CLOSE, new AtomicInteger()).timeout(Duration.ofSeconds(10))) {
            OliviaDbException e =
                    assertThrows(OliviaDbException.OutcomeUnknownException.class, () -> c.txn(ConcurrencyTest.empty()));
            assertTrue(e.getMessage().contains("connection ended"), e.getMessage());
        }
    }
}
