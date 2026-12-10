// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/**
 * The pool of native connections (issues 51 and 52): spreads requests, replaces a connection that
 * ended, sends again what could not have been applied and never what could. An in-process server
 * that speaks the handshake and answers each connection as the test says.
 */
class NativePoolTest {
    enum Mode {
        /** A JSON frame with status 200. */
        OK,
        /** An ERROR frame, 404. */
        NOT_FOUND,
        /** Reads the request and closes the connection. */
        CLOSE,
        /** An ERROR frame, 503 with retryable false, then the connection ends. */
        REFUSE,
        /** An ERROR frame, 503 with retryable true, then the connection ends. */
        REFUSE_RETRY,
        /** Not used by a test that needs a quiet connection. */
        UNUSED
    }

    /** A server whose n-th connection behaves as {@code modes} says; counts connections and requests. */
    static final class Server implements AutoCloseable {
        final ServerSocket ss;
        final AtomicInteger connections = new AtomicInteger();
        final AtomicInteger requests = new AtomicInteger();
        final List<Socket> sockets = new CopyOnWriteArrayList<>();

        Server(IntFunction<Mode> modes) throws IOException {
            ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = ss.accept();
                        sockets.add(s);
                        Mode m = modes.apply(connections.getAndIncrement());
                        Thread c = new Thread(() -> serve(s, m));
                        c.setDaemon(true);
                        c.start();
                    }
                } catch (IOException e) {
                    // closed
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void serve(Socket s, Mode mode) {
            try (s) {
                s.setSoTimeout(30_000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                NativeFailuresTest.readFrame(in);
                NativeFailuresTest.readFrame(in);
                out.write(
                        NativeFailuresTest.frame(0x02, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0, 0}));
                out.write(NativeFailuresTest.frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                while (true) {
                    int[] f = NativeFailuresTest.readFrame(in);
                    if (f == null) {
                        return;
                    }
                    if (f[0] != 0x10) {
                        continue;
                    }
                    requests.incrementAndGet();
                    switch (mode) {
                        case OK -> out.write(NativeFailuresTest.frame(0x13, f[1], ok()));
                        case NOT_FOUND ->
                            out.write(NativeFailuresTest.frame(
                                    0x14, f[1], NativeFailuresTest.status(404, "not-found", "x")));
                        case CLOSE -> {
                            return;
                        }
                        case REFUSE, REFUSE_RETRY -> {
                            byte[] j = ("{\"status\":503,\"type\":\"unavailable\",\"detail\":\"x\",\"retryable\":"
                                            + (mode == Mode.REFUSE_RETRY)
                                            + "}")
                                    .getBytes();
                            out.write(NativeFailuresTest.frame(
                                    0x14,
                                    f[1],
                                    java.nio.ByteBuffer.allocate(3 + j.length)
                                            .putShort((short) 503)
                                            .put((byte) j.length)
                                            .put(j)
                                            .array()));
                            out.flush();
                            return;
                        }
                        default -> throw new IllegalStateException();
                    }
                    out.flush();
                }
            } catch (IOException e) {
                // the test ended
            }
        }

        static byte[] ok() {
            byte[] j = "{}".getBytes();
            return java.nio.ByteBuffer.allocate(3 + j.length)
                    .putShort((short) 200)
                    .put((byte) j.length)
                    .put(j)
                    .array();
        }

        int port() {
            return ss.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            ss.close();
            sockets.forEach(s -> {
                try {
                    s.close();
                } catch (IOException e) {
                    // already closed
                }
            });
        }
    }

    static NativePool pool(Server s, int size) {
        return NativePool.of(
                () -> NativeClient.connectTcp("127.0.0.1", s.port(), "token", "k")
                        .keepalive(null),
                size);
    }

    static JsonNode empty() {
        return ConcurrencyTest.empty();
    }

    @Test
    void requestsAreSpreadOverTheConnectionsAndOpenedWhenNeeded() throws Exception {
        try (Server s = new Server(n -> Mode.OK);
                NativePool p = pool(s, 3)) {
            assertEquals(0, p.open(), "no connection before the first request");
            for (int i = 0; i < 6; i++) {
                assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            }
            assertEquals(3, s.connections.get());
            assertEquals(3, p.open());
            assertEquals(6, s.requests.get());
        }
    }

    @Test
    void aWriteOnAConnectionThatEndedWhileIdleIsSentOnANewConnectionOnce() throws Exception {
        try (Server s = new Server(n -> Mode.OK);
                NativePool p = pool(s, 1)) {
            assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            s.sockets.get(0).close(); // a restart: the server's side of the connection goes
            long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (p.open() > 0 && System.nanoTime() < end) {
                Thread.sleep(10);
            }
            assertEquals(0, p.open(), "the client noticed the end");
            assertEquals(200, p.write("POST", "Shelf/y", empty()).status);
            assertEquals(2, s.connections.get());
            assertEquals(2, s.requests.get(), "each write was sent once");
        }
    }

    @Test
    void aReadOnAConnectionThatEndsIsSentAgainOnANewOne() throws Exception {
        try (Server s = new Server(n -> n == 0 ? Mode.CLOSE : Mode.NOT_FOUND);
                NativePool p = pool(s, 1)) {
            // The first connection ends while the read waits; the read goes again and meets the
            // server's answer of the second connection.
            assertThrows(OliviaDbException.NotFoundException.class, () -> p.get("Shelf/x", Map.of()));
            assertEquals(2, s.connections.get());
            assertEquals(2, s.requests.get());
        }
    }

    @Test
    void aWriteThatWasSentAndGotNoAnswerIsNeverSentAgain() throws Exception {
        try (Server s = new Server(n -> n == 0 ? Mode.CLOSE : Mode.OK);
                NativePool p = pool(s, 1)) {
            assertThrows(OliviaDbException.OutcomeUnknownException.class, () -> p.write("POST", "Shelf/x", empty()));
            assertEquals(1, s.requests.get(), "sent once, never again");
            assertEquals(1, s.connections.get());
            // The next request finds the connection ended and uses a new one.
            assertEquals(200, p.write("POST", "Shelf/y", empty()).status);
            assertEquals(2, s.connections.get());
            assertEquals(2, s.requests.get());
        }
    }

    @Test
    void aWriteTheServerRefusedIsNotSentAgainUnlessItSaysItMayBe() throws Exception {
        // 503 with retryable false, then the connection ends: the refusal was an answer, the
        // ended connection is not a request that never left.
        for (int i = 0; i < 20; i++) {
            try (Server s = new Server(n -> n == 0 ? Mode.REFUSE : Mode.OK);
                    NativePool p = pool(s, 1)) {
                assertThrows(OliviaDbException.UnavailableException.class, () -> p.write("POST", "Shelf/x", empty()));
                Thread.sleep(30);
                assertEquals(1, s.requests.get(), "the refused write was sent again");
            }
        }
        // A refusal marked retryable is sent again, on a new connection.
        try (Server s = new Server(n -> n == 0 ? Mode.REFUSE_RETRY : Mode.OK);
                NativePool p = pool(s, 1)) {
            assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            assertEquals(2, s.connections.get());
            assertEquals(2, s.requests.get());
        }
    }

    @Test
    void theNodesAreTriedInOrderAndTheLastOneThatAnsweredFirst() throws Exception {
        Server down = new Server(n -> Mode.OK);
        int downPort = down.port();
        down.close();
        try (Server up = new Server(n -> Mode.OK);
                NativePool p =
                        NativePool.tcp(List.of("127.0.0.1:" + downPort, "127.0.0.1:" + up.port()), "token", "k", 1)) {
            assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            assertEquals(1, up.connections.get());
        }
    }

    @Test
    void noNodeAnswersIsUnavailableNotAnIoException() throws Exception {
        Server down = new Server(n -> Mode.OK);
        int port = down.port();
        down.close();
        try (NativePool p = NativePool.tcp(List.of("127.0.0.1:" + port), "token", "k", 1)) {
            assertThrows(OliviaDbException.UnavailableException.class, () -> p.write("POST", "Shelf/x", empty()));
        }
    }

    @Test
    void aClosedPoolRefusesRequests() throws Exception {
        try (Server s = new Server(n -> Mode.OK)) {
            NativePool p = pool(s, 1);
            p.close();
            assertTrue(p.isClosed());
            assertThrows(OliviaDbException.UnavailableException.class, () -> p.write("POST", "Shelf/x", empty()));
        }
    }
}
