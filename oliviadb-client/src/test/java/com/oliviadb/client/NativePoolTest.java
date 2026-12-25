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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
        UNUSED,
        /** 200 after 40 ms, or 429 when more than READY's max_streams are in flight. */
        SLOW,
        /** Accepts the connection and says nothing at all. */
        SILENT
    }

    /** A server whose n-th connection behaves as {@code modes} says; counts connections and requests. */
    static final class Server implements AutoCloseable {
        final ServerSocket ss;
        final AtomicInteger connections = new AtomicInteger();
        final AtomicInteger requests = new AtomicInteger();
        final List<Socket> sockets = new CopyOnWriteArrayList<>();
        int maxFrame = 1 << 20;
        int maxStreams = 0;
        final AtomicInteger inflight = new AtomicInteger();
        final AtomicInteger peak = new AtomicInteger();

        Server(IntFunction<Mode> modes) throws IOException {
            this(modes, 1 << 20, 0);
        }

        /** READY gives {@code maxFrame} and, when above 0, {@code max_streams}. */
        Server(IntFunction<Mode> modes, int maxFrame, int maxStreams) throws IOException {
            this.maxFrame = maxFrame;
            this.maxStreams = maxStreams;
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
                if (mode == Mode.SILENT) {
                    s.getInputStream().read(); // until the client gives up
                    return;
                }
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                NativeFailuresTest.readFrame(in);
                NativeFailuresTest.readFrame(in);
                java.io.ByteArrayOutputStream ready = new java.io.ByteArrayOutputStream();
                ready.write(new byte[] {0, 1, 4, 't', 'e', 's', 't'});
                ready.write(java.nio.ByteBuffer.allocate(4).putInt(maxFrame).array());
                if (maxStreams > 0) {
                    byte[] v = Integer.toString(maxStreams).getBytes();
                    ready.write(1);
                    ready.write(11);
                    ready.write("max_streams".getBytes());
                    ready.write(v.length);
                    ready.write(v);
                } else {
                    ready.write(0);
                }
                out.write(NativeFailuresTest.frame(0x02, 1, ready.toByteArray()));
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
                        case SLOW -> {
                            int now = inflight.incrementAndGet();
                            peak.accumulateAndGet(now, Math::max);
                            int stream = f[1];
                            Thread t = new Thread(() -> {
                                try {
                                    Thread.sleep(40);
                                    inflight.decrementAndGet();
                                    synchronized (out) {
                                        byte[] body = now > maxStreams ? status429() : ok();
                                        out.write(
                                                NativeFailuresTest.frame(now > maxStreams ? 0x14 : 0x13, stream, body));
                                        out.flush();
                                    }
                                } catch (IOException | InterruptedException e) {
                                    // the test ended
                                }
                            });
                            t.setDaemon(true);
                            t.start();
                        }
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
                            // End the connection the way a server does after its answer: stop
                            // writing, then read what the client still sends. Closing with
                            // unread input makes the kernel send a reset, which can discard
                            // the answer before the client reads it (seen on Linux runners).
                            s.shutdownOutput();
                            s.setSoTimeout(2000);
                            try {
                                while (in.read() >= 0) {
                                    // drain
                                }
                            } catch (IOException drained) {
                                // the client closed first, or the timeout passed
                            }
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

        static byte[] status429() {
            byte[] j = "{\"status\":429,\"type\":\"too-many\",\"detail\":\"x\",\"retryable\":true}".getBytes();
            return java.nio.ByteBuffer.allocate(3 + j.length)
                    .putShort((short) 429)
                    .put((byte) j.length)
                    .put(j)
                    .array();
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

    /** The pool is the starter's default transport: count and sum are read through it (OliviaDB/oliviadb#317). */
    @Test
    void aCountIsReadThroughTheDefaultTransport() throws Exception {
        try (Server s = new Server(n -> Mode.OK);
                NativePool p = pool(s, 1)) {
            assertTrue(p.count(false, "Shelf", Map.of("count", "true")).isObject());
            assertTrue(p.count(true, "by_name", Map.of("count", "true")).isObject());
            assertEquals(2, s.requests.get());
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
    void anAsyncTransactionWithNoAnswerIsNeverResent() throws Exception {
        try (Server s = new Server(n -> n == 0 ? Mode.CLOSE : Mode.OK);
                NativePool p = pool(s, 1)) {
            var result = p.txnAsync(empty());
            assertInstanceOf(
                    OliviaDbException.OutcomeUnknownException.class,
                    assertThrows(
                                    java.util.concurrent.ExecutionException.class,
                                    () -> result.get(5, java.util.concurrent.TimeUnit.SECONDS))
                            .getCause());
            assertEquals(1, s.connections.get());
            assertEquals(1, s.requests.get());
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
        // (Repeated: the client may read the answer before it sees the connection end.)
        for (int i = 0; i < 50; i++) {
            try (Server s = new Server(n -> n == 0 ? Mode.REFUSE_RETRY : Mode.OK);
                    NativePool p = pool(s, 1)) {
                assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
                assertEquals(2, s.connections.get());
                assertEquals(2, s.requests.get());
            }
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

    /** Refs OliviaDB/oliviadb#158, #111: the wait before a connect grows with each failure, within the cap, with jitter. */
    @Test
    void connectsAfterFailuresWaitLongerAndLongerUpToTheCapWithJitter() throws Exception {
        Server down = new Server(n -> Mode.OK);
        int port = down.port();
        down.close();
        List<ReconnectEvent> events = new CopyOnWriteArrayList<>();
        try (NativePool p = NativePool.tcp(List.of("127.0.0.1:" + port), "token", "k", 1)
                .backoff(Duration.ofMillis(40), Duration.ofMillis(160))
                .retry(Duration.ZERO, 0)
                .onReconnect(e -> {
                    events.add(e);
                    throw new IllegalStateException("a hook cannot fail a request");
                })) {
            for (int i = 0; i < 7; i++) {
                assertThrows(OliviaDbException.UnavailableException.class, () -> p.get("Shelf/x", Map.of()));
            }
        }
        assertEquals(7, events.size());
        long[] base = {0, 40, 80, 160, 160, 160, 160};
        for (int i = 0; i < events.size(); i++) {
            ReconnectEvent e = events.get(i);
            assertEquals(i + 1, e.attempt());
            assertNotNull(e.failure(), "no server: every attempt fails");
            long ms = e.delay().toMillis();
            assertTrue(
                    ms <= base[i] && ms >= base[i] / 2,
                    "attempt " + e.attempt() + " waited " + ms + " ms, base " + base[i]);
        }
        // Jitter: the waits of the capped attempts are not all the same.
        assertTrue(
                events.subList(3, 7).stream()
                                .map(ReconnectEvent::delay)
                                .distinct()
                                .count()
                        > 1,
                events.toString());
        // Growing: what the pool waited in all is at least the sum of the lower bounds.
        assertTrue(events.stream().mapToLong(e -> e.delay().toMillis()).sum() >= 20 + 40 + 80 * 4, events.toString());
    }

    /** A connect that works resets the wait, and is reported without a failure. */
    @Test
    void aConnectThatWorksIsReportedAndResetsTheWait() throws Exception {
        try (Server s = new Server(n -> Mode.NOT_FOUND)) {
            List<ReconnectEvent> events = new CopyOnWriteArrayList<>();
            try (NativePool p = pool(s, 1).onReconnect(events::add)) {
                assertThrows(OliviaDbException.NotFoundException.class, () -> p.get("Shelf/x", Map.of()));
            }
            assertEquals(1, events.size());
            assertNull(events.get(0).failure());
            assertEquals(Duration.ZERO, events.get(0).delay());
            assertEquals(1, events.get(0).attempt());
        }
    }

    /** Refs OliviaDB/oliviadb#111: a request sent again on a new connection is reported. */
    @Test
    void aRequestSentAgainOnANewConnectionIsReported() throws Exception {
        try (Server s = new Server(n -> n == 0 ? Mode.CLOSE : Mode.NOT_FOUND)) {
            List<NativePool.RetryEvent> retries = new CopyOnWriteArrayList<>();
            try (NativePool p = pool(s, 1).onRetry(retries::add)) {
                assertThrows(OliviaDbException.NotFoundException.class, () -> p.get("Shelf/x", Map.of()));
            }
            assertEquals(1, retries.size());
            assertTrue(retries.get(0).cause() instanceof OliviaDbException.UnavailableException);
        }
    }

    /** Refs OliviaDB/oliviadb#111, #158: several onReconnect and onRetry listeners all hear, even when one throws. */
    @Test
    void severalListenersForReconnectAndRetryAllHearWhenOneThrows() throws Exception {
        try (Server s = new Server(n -> n == 0 ? Mode.CLOSE : Mode.NOT_FOUND)) {
            List<ReconnectEvent> firstReconnect = new CopyOnWriteArrayList<>();
            List<ReconnectEvent> secondReconnect = new CopyOnWriteArrayList<>();
            List<NativePool.RetryEvent> firstRetry = new CopyOnWriteArrayList<>();
            List<NativePool.RetryEvent> secondRetry = new CopyOnWriteArrayList<>();
            try (NativePool p = pool(s, 1)
                    .onReconnect(e -> {
                        firstReconnect.add(e);
                        throw new IllegalStateException("first reconnect hook");
                    })
                    .onReconnect(secondReconnect::add)
                    .onRetry(e -> {
                        firstRetry.add(e);
                        throw new IllegalStateException("first retry hook");
                    })
                    .onRetry(secondRetry::add)) {
                assertThrows(OliviaDbException.NotFoundException.class, () -> p.get("Shelf/x", Map.of()));
            }
            assertEquals(2, firstReconnect.size());
            assertEquals(firstReconnect, secondReconnect);
            assertEquals(0, secondReconnect.get(0).slot());
            assertTrue(secondReconnect.get(0).connected());
            assertEquals(1, firstRetry.size());
            assertEquals(firstRetry, secondRetry);
            assertTrue(secondRetry.get(0).cause() instanceof OliviaDbException.UnavailableException);
        }
    }

    @Test
    void closeDoesNotWaitForAConnectingVirtualThread() throws Exception {
        // Tests compile to Java 17, but check.sh runs them on JDK 21.
        org.junit.jupiter.api.Assumptions.assumeTrue(Runtime.version().feature() >= 21);
        try (Server s = new Server(n -> Mode.OK)) {
            ExecutorService threads = (ExecutorService)
                    Executors.class.getMethod("newVirtualThreadPerTaskExecutor").invoke(null);
            CountDownLatch connecting = new CountDownLatch(1);
            CountDownLatch allowConnect = new CountDownLatch(1);
            try (NativePool pool = NativePool.of(
                    () -> {
                        connecting.countDown();
                        try {
                            if (!allowConnect.await(10, TimeUnit.SECONDS)) {
                                throw new AssertionError("connection was not released");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(e);
                        }
                        return NativeClient.connectTcp("127.0.0.1", s.port(), "token", "k")
                                .keepalive(null);
                    },
                    1)) {
                var pending = threads.submit(() -> assertThrows(
                        OliviaDbException.UnavailableException.class, () -> pool.get("Shelf/x", Map.of())));
                try {
                    assertTrue(connecting.await(5, TimeUnit.SECONDS));
                    threads.submit(pool::close).get(5, TimeUnit.SECONDS);
                } finally {
                    allowConnect.countDown();
                }
                pending.get(5, TimeUnit.SECONDS);
                assertEquals(0, pool.open());
                assertEquals(0, s.requests.get());
            } finally {
                threads.shutdownNow();
            }
        }
    }

    @Test
    void aRequestLargerThanMaxFrameIsRefusedLocallyAndTheConnectionGoesOn() throws Exception {
        // Issue 175: the server closed the connection on it and every thread lost it.
        try (Server s = new Server(n -> Mode.OK, 4096, 0);
                NativePool p = pool(s, 1)) {
            JsonNode big = ConcurrencyTest.empty().deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) big).put("memo", "x".repeat(10_000));
            OliviaDbException e = assertThrows(OliviaDbException.class, () -> p.write("POST", "Shelf/x", big));
            assertEquals(413, e.status());
            assertFalse(e instanceof OliviaDbException.OutcomeUnknownException);
            assertEquals(0, s.requests.get(), "nothing was sent");
            assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            assertEquals(1, s.connections.get());
        }
    }

    @Test
    void requestsInFlightStayWithinTheMaxStreamsOfReady() throws Exception {
        // Issue 176: more requests than max_streams were sent and the excess was answered 429.
        try (Server s = new Server(n -> Mode.SLOW, 1 << 20, 2);
                NativePool p = pool(s, 1)) {
            var ex = java.util.concurrent.Executors.newFixedThreadPool(8);
            try {
                List<java.util.concurrent.Future<Integer>> fs = new java.util.ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    fs.add(ex.submit(() -> p.write("POST", "Shelf/x", empty()).status));
                }
                for (var f : fs) {
                    assertEquals(200, f.get());
                }
            } finally {
                ex.shutdownNow();
            }
            assertTrue(s.peak.get() <= 2, s.peak.get() + " requests in flight at once");
            assertEquals(8, s.requests.get());
        }
    }

    @Test
    void aNodeThatAcceptsAndStaysSilentIsPassedOverAfterTheConnectTimeout() throws Exception {
        // Issue 159: the handshake had no timeout; the pool never reached the second node.
        try (Server silent = new Server(n -> Mode.SILENT);
                Server up = new Server(n -> Mode.OK);
                NativePool p = NativePool.tcp(
                        List.of("127.0.0.1:" + silent.port(), "127.0.0.1:" + up.port()),
                        "token",
                        "k",
                        1,
                        Duration.ofMillis(300))) {
            long t0 = System.nanoTime();
            assertEquals(200, p.write("POST", "Shelf/x", empty()).status);
            assertTrue(Duration.ofNanos(System.nanoTime() - t0).toSeconds() < 10, "waited far too long");
            assertEquals(1, up.connections.get());
        }
    }

    @Test
    void aSlotIsNotHeldWhileANodeIsConnectingSoThePoolCanClose() throws Exception {
        try (Server silent = new Server(n -> Mode.SILENT)) {
            NativePool p =
                    NativePool.tcp(List.of("127.0.0.1:" + silent.port()), "token", "k", 1, Duration.ofSeconds(20));
            Thread t = new Thread(() -> {
                try {
                    p.write("POST", "Shelf/x", empty());
                } catch (RuntimeException e) {
                    // refused when the pool closes
                }
            });
            t.setDaemon(true);
            t.start();
            Thread.sleep(300);
            long t0 = System.nanoTime();
            p.close(); // took the slot's lock, which the connect held
            assertTrue(Duration.ofNanos(System.nanoTime() - t0).toSeconds() < 5, "close waited for the connect");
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
