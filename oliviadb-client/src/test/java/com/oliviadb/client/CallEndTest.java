// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * How a call ends when the caller stops waiting: an interrupted write has an unknown outcome, and a
 * native call keeps its timeout while its request waits to be written.
 */
@Timeout(60)
class CallEndTest {
    private static Throwable interrupted(Runnable call, CountDownLatch received) throws Exception {
        var failure = new AtomicReference<Throwable>();
        var flag = new AtomicReference<Boolean>();
        Thread t = new Thread(() -> {
            try {
                call.run();
            } catch (Throwable e) {
                failure.set(e);
            }
            flag.set(Thread.currentThread().isInterrupted());
        });
        t.start();
        assertTrue(received.await(20, TimeUnit.SECONDS));
        t.interrupt();
        t.join(20_000);
        assertEquals(Boolean.TRUE, flag.get(), "the interrupt flag stays set");
        return failure.get();
    }

    private static ObjectNode body() {
        return OliviaDbClient.JSON.createObjectNode().put("a", 1);
    }

    @Test
    void anInterruptedNativeWriteHasAnUnknownOutcome() throws Exception {
        var requests = new AtomicInteger();
        var received = new CountDownLatch(1);
        try (NativeClient c = NativeFailuresTest.connect(NativeFailuresTest.Mode.SILENT, requests)) {
            new Thread(() -> {
                        while (requests.get() == 0) {
                            Thread.onSpinWait();
                        }
                        received.countDown();
                    })
                    .start();
            assertInstanceOf(
                    OliviaDbException.OutcomeUnknownException.class,
                    interrupted(() -> c.write("POST", "Shelf/x", body()), received));
        }
    }

    @Test
    void anInterruptedHttpWriteHasAnUnknownOutcome() throws Exception {
        var received = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> received.countDown()); // never answers
        server.start();
        try (var c = OliviaDbClient.builder(java.net.URI.create(
                        "http://127.0.0.1:" + server.getAddress().getPort()))
                .token("t")
                .build()) {
            assertInstanceOf(
                    OliviaDbException.OutcomeUnknownException.class,
                    interrupted(() -> c.requestKeyed("POST", "/v1/txn", Map.of("ops", new int[0]), "k1"), received));
        } finally {
            server.stop(0);
        }
    }

    /** Completes the handshake, with {@code max_streams} when not zero, then reads nothing more. */
    private static int deaf(int maxStreams, CountDownLatch end) throws IOException {
        var ss = new ServerSocket();
        ss.setReceiveBufferSize(4096);
        ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        var t = new Thread(() -> {
            try (ss;
                    Socket s = ss.accept()) {
                var in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                NativeFailuresTest.readFrame(in);
                NativeFailuresTest.readFrame(in);
                var ready = new java.io.ByteArrayOutputStream();
                ready.write(new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0});
                if (maxStreams == 0) {
                    ready.write(0);
                } else {
                    ready.write(new byte[] {1, 11});
                    ready.write("max_streams".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    ready.write(1);
                    ready.write('0' + maxStreams);
                }
                out.write(NativeFailuresTest.frame(0x02, 1, ready.toByteArray()));
                out.write(NativeFailuresTest.frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                out.flush();
                end.await(60, TimeUnit.SECONDS);
            } catch (IOException | InterruptedException e) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    private static Throwable failureWithin(CompletableFuture<?> call, int seconds) throws Exception {
        try {
            call.get(seconds, TimeUnit.SECONDS);
            return null;
        } catch (java.util.concurrent.ExecutionException e) {
            return e.getCause();
        }
    }

    @Test
    void aWriteTheServerDoesNotReadEndsWithItsTimeout() throws Exception {
        var end = new CountDownLatch(1);
        try (var c =
                NativeClient.connectTcp("127.0.0.1", deaf(0, end), "token", "k").keepalive(null)) {
            c.timeout(Duration.ofSeconds(1));
            var big = OliviaDbClient.JSON.createObjectNode().put("a", "x".repeat(900_000));
            var all = CompletableFuture.runAsync(() -> {
                // Until the socket's buffers are full and a write blocks.
                for (int i = 0; i < 40 && !c.isClosed(); i++) {
                    try {
                        c.write("POST", "Shelf/x", big);
                    } catch (OliviaDbException expected) {
                        // timed out
                    }
                }
            });
            all.get(30, TimeUnit.SECONDS);
            assertTrue(c.isClosed(), "a write that cannot end ends the connection");
        } finally {
            end.countDown();
        }
    }

    @Test
    void aCallWaitingForAStreamSlotKeepsItsTimeout() throws Exception {
        var end = new CountDownLatch(1);
        try (var c =
                NativeClient.connectTcp("127.0.0.1", deaf(1, end), "token", "k").keepalive(null)) {
            var holds = c.txnAsync(body()); // the only slot, for the default 30 s
            var waits = c.withTimeout(Duration.ofMillis(500), () -> c.txnAsync(body()));
            assertInstanceOf(OliviaDbException.class, failureWithin(waits, 10));
            var sync = CompletableFuture.supplyAsync(
                    () -> c.withTimeout(Duration.ofMillis(500), () -> c.write("POST", "Shelf/x", body())));
            var failure = failureWithin(sync, 10);
            assertInstanceOf(OliviaDbException.class, failure);
            assertFalse(failure instanceof OliviaDbException.OutcomeUnknownException, "nothing was sent");
            assertFalse(holds.isDone());
        } finally {
            end.countDown();
        }
    }
}
