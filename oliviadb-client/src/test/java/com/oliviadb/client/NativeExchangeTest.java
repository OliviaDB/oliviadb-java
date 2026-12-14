// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static com.oliviadb.client.NativeFailuresTest.frame;
import static com.oliviadb.client.NativeFailuresTest.readFrame;
import static com.oliviadb.client.NativeFailuresTest.status;
import static org.junit.jupiter.api.Assertions.*;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class NativeExchangeTest {
    @FunctionalInterface
    interface Script {
        void run(DataInputStream in, OutputStream out) throws Exception;
    }

    /** In-process server using the native handshake in spec/native-protocol.md section 3. */
    static final class Peer implements AutoCloseable {
        private final ServerSocket listener;
        final CompletableFuture<Void> finished = new CompletableFuture<>();

        Peer(Script script) throws Exception {
            listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            Thread peer = new Thread(() -> {
                try (var socket = listener.accept()) {
                    socket.setSoTimeout(5000);
                    var in = new DataInputStream(socket.getInputStream());
                    var out = socket.getOutputStream();
                    readFrame(in);
                    readFrame(in);
                    out.write(frame(0x02, 1, new byte[] {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0, 0}));
                    out.write(frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                    script.run(in, out);
                    finished.complete(null);
                } catch (Throwable failure) {
                    finished.completeExceptionally(failure);
                }
            });
            peer.setDaemon(true);
            peer.start();
        }

        NativeClient connect() throws Exception {
            return NativeClient.connectTcp("127.0.0.1", listener.getLocalPort(), "token", "k")
                    .keepalive(null)
                    .timeout(Duration.ofSeconds(5));
        }

        @Override
        public void close() throws java.io.IOException {
            listener.close();
        }
    }

    static int request(DataInputStream in) throws Exception {
        int[] f = readFrame(in);
        assertNotNull(f, "expected REQUEST");
        assertEquals(0x10, f[0]);
        return f[1];
    }

    static void cancel(DataInputStream in, int stream) throws Exception {
        assertEquals(10, in.readInt());
        assertEquals(0x20, in.readUnsignedByte());
        assertEquals(0, in.readUnsignedByte());
        assertEquals(0, in.readInt());
        assertEquals(stream, in.readInt());
    }

    @Test
    void nativeFuturesDemultiplexOutOfOrderAndCallbacksDoNotRunOnTheReader() throws Exception {
        var waiting = new CompletableFuture<Integer>();
        var attached = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        try (var peer = new Peer((in, out) -> {
                    int first = request(in);
                    waiting.complete(first);
                    int second = request(in);
                    assertNotEquals(first, second);
                    attached.get(5, TimeUnit.SECONDS);
                    out.write(frame(0x13, second, status(200, "ok", "second")));
                    release.get(5, TimeUnit.SECONDS);
                    out.write(frame(0x13, first, status(200, "ok", "first")));
                });
                var client = peer.connect()) {
            var first = client.txnAsync(null);
            waiting.get(5, TimeUnit.SECONDS);
            var second = client.txnAsync(null).thenApply(a -> {
                release.complete(null);
                // The reader must be able to deliver the other reply while this callback waits.
                try {
                    return a.body.path("detail").asText() + "/"
                            + first.get(5, TimeUnit.SECONDS).body.path("detail").asText();
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
            attached.complete(null);
            assertEquals("second/first", second.get(5, TimeUnit.SECONDS));
            peer.finished.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void cancellingOrTimingOutATypedFutureSendsCancelForItsStream() throws Exception {
        for (boolean timeout : new boolean[] {false, true}) {
            var onWire = new CompletableFuture<Integer>();
            try (var peer = new Peer((in, out) -> {
                        int stream = request(in);
                        onWire.complete(stream);
                        cancel(in, stream);
                    });
                    var client = peer.connect()) {
                var result = new com.oliviadb.client.dsl.Db(client)
                        .getUntyped(com.oliviadb.client.dsl.Path.root("Shelf").key("x"))
                        .sendAsync();
                onWire.get(5, TimeUnit.SECONDS);
                if (timeout) {
                    result.orTimeout(10, TimeUnit.MILLISECONDS);
                    assertInstanceOf(
                            TimeoutException.class,
                            assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS))
                                    .getCause());
                } else {
                    assertTrue(result.cancel(true));
                }
                peer.finished.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void aNativeReadStillUsesItsRouteAndDeliversAProblem() throws Exception {
        try (var peer = new Peer(
                        (in, out) -> out.write(frame(0x14, request(in), status(404, "not-found", "no node"))));
                var client = peer.connect()) {
            var result = client.getAsync("Shelf/x", Map.of());
            assertInstanceOf(
                    OliviaDbException.NotFoundException.class,
                    assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS))
                            .getCause());
        }
    }
}
