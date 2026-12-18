// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static com.oliviadb.client.NativeExchangeTest.request;
import static com.oliviadb.client.NativeFailuresTest.frame;
import static org.junit.jupiter.api.Assertions.*;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * STARTED, the acknowledgement of a change stream (OliviaDB/oliviadb#379; spec native-protocol.md 3:
 * HELLO option {@code change_started=1}, opcode 0x18; 4, "Starting a change stream"; HTTP: the
 * {@code started} event). The fake servers fix a stream's start 300 ms after they read the request,
 * as a server that resolves {@code now} late does: a client that returned before the acknowledgement
 * and wrote at once would write before the start and miss it. Against a server without the
 * acknowledgement the start is unconfirmed.
 */
class ChangeStartedTest {
    private static final long LATE = 300;

    private static byte[] ready(boolean ack) {
        byte[] head = {0, 1, 4, 't', 'e', 's', 't', 0, 0x10, 0, 0};
        if (!ack) {
            return concat(head, new byte[] {0});
        }
        byte[] opt = "change_started".getBytes(StandardCharsets.UTF_8);
        byte[] o = new byte[1 + 1 + opt.length + 2];
        o[0] = 1;
        o[1] = (byte) opt.length;
        System.arraycopy(opt, 0, o, 2, opt.length);
        o[o.length - 2] = 1;
        o[o.length - 1] = '1';
        return concat(head, o);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** One native connection: READY (with the acknowledgement or not), then the first request. */
    private static ServerSocket nativeServer(boolean ack, List<Integer> log, List<String> hello) throws Exception {
        ServerSocket l = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (var s = l.accept()) {
                s.setSoTimeout(10000);
                var in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                int n = in.readInt();
                hello.add(new String(in.readNBytes(n), StandardCharsets.ISO_8859_1));
                n = in.readInt();
                in.readNBytes(n);
                out.write(frame(0x02, 1, ready(ack)));
                out.write(frame(0x04, 1, new byte[] {1, 't', 1, 'p'}));
                int stream = request(in);
                Thread.sleep(LATE);
                int start = log.size();
                if (ack) {
                    String p = Integer.toString(start);
                    byte[] b = new byte[1 + p.length()];
                    b[0] = (byte) p.length();
                    System.arraycopy(p.getBytes(StandardCharsets.UTF_8), 0, b, 1, p.length());
                    out.write(frame(0x18, stream, b));
                }
                int sent = start;
                for (int i = 0; i < 100; i++) {
                    while (sent < log.size()) {
                        out.write(frame(0x15, stream, new byte[] {0}));
                        sent++;
                    }
                    Thread.sleep(50);
                }
            } catch (Throwable ignored) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return l;
    }

    @Test
    void aWriteRightAfterTheWatchReturnsIsDelivered() throws Exception {
        var log = new CopyOnWriteArrayList<Integer>();
        var hello = new CopyOnWriteArrayList<String>();
        try (var l = nativeServer(true, log, hello);
                var client = NativeClient.connectTcp("127.0.0.1", l.getLocalPort(), "token", "k")
                        .keepalive(null)
                        .timeout(Duration.ofSeconds(5));
                var changes = client.changes(List.of("Shelf/*"), "now")) {
            assertTrue(hello.get(0).contains("change_started"), "HELLO offers the option");
            assertEquals("0", changes.startPosition().orElseThrow());
            assertTrue(changes.startConfirmed());
            log.add(1);
            assertTrue(changes.hasNext(), "the write made after the call returned is on the stream");
        }
    }

    @Test
    void aServerWithoutStartedLeavesTheStartUnconfirmed() throws Exception {
        var log = new CopyOnWriteArrayList<Integer>();
        try (var l = nativeServer(false, log, new CopyOnWriteArrayList<>());
                var client = NativeClient.connectTcp("127.0.0.1", l.getLocalPort(), "token", "k")
                        .keepalive(null)
                        .timeout(Duration.ofSeconds(5))) {
            long t = System.nanoTime();
            var changes = client.changes(List.of("Shelf/*"), "now");
            assertTrue(System.nanoTime() - t < LATE * 1_000_000, "no wait for an acknowledgement that will not come");
            assertTrue(changes.startPosition().isEmpty());
            assertFalse(changes.startConfirmed());
            changes.close();
        }
    }

    private static final class Shelves implements com.oliviadb.client.dsl.CanWatch<Object> {
        @Override
        public com.oliviadb.client.dsl.Path path() {
            return com.oliviadb.client.dsl.Path.of("Shelf/x");
        }

        @Override
        public java.util.Map<String, com.oliviadb.client.dsl.ModelType<?>> watchTypes() {
            return java.util.Map.of();
        }
    }

    @Test
    void theTypedChangeStreamExposesTheStart() throws Exception {
        var log = new CopyOnWriteArrayList<Integer>();
        try (var l = nativeServer(true, log, new CopyOnWriteArrayList<>());
                var client = NativeClient.connectTcp("127.0.0.1", l.getLocalPort(), "token", "k")
                        .keepalive(null)
                        .timeout(Duration.ofSeconds(5))) {
            long t = System.nanoTime();
            try (var stream = new com.oliviadb.client.dsl.NativeDb(client).watch(new Shelves()).stream()) {
                assertTrue(System.nanoTime() - t >= LATE * 800_000, "returned only after the start was fixed");
                assertEquals("0", stream.startPosition().orElseThrow());
                assertTrue(stream.startConfirmed());
            }
        }
    }

    @Test
    void theTypedChangeStreamOfAnOlderServerIsUnconfirmed() throws Exception {
        try (var l = nativeServer(false, new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
                var client = NativeClient.connectTcp("127.0.0.1", l.getLocalPort(), "token", "k")
                        .keepalive(null)
                        .timeout(Duration.ofSeconds(5));
                var stream = new com.oliviadb.client.dsl.NativeDb(client).watch(new Shelves()).stream()) {
            assertTrue(stream.startPosition().isEmpty());
            assertFalse(stream.startConfirmed());
        }
    }

    private static volatile String lastRequest = "";

    private static ServerSocket sseServer(boolean ack, List<Integer> log) throws Exception {
        ServerSocket l = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (var s = l.accept()) {
                var in = s.getInputStream();
                int state = 0;
                var head = new StringBuilder();
                while (state < 4) { // the request's end: CR LF CR LF
                    int c = in.read();
                    head.append((char) c);
                    state = (c == '\r' && (state == 0 || state == 2)) || (c == '\n' && (state == 1 || state == 3))
                            ? state + 1
                            : (c == '\r' ? 1 : 0);
                }
                lastRequest = head.toString();
                OutputStream out = s.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
                Thread.sleep(LATE);
                int start = log.size();
                if (ack) {
                    out.write(("event: started\ndata: {\"position\": \"" + start + "\"}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                int sent = start;
                for (int i = 0; i < 100; i++) {
                    while (sent < log.size()) {
                        sent++;
                        out.write(("id: " + sent + "\nevent: change\ndata: {\"position\": \"" + sent + "\"}\n\n")
                                .getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                    Thread.sleep(50);
                }
            } catch (Throwable ignored) {
                // the test ended
            }
        });
        t.setDaemon(true);
        t.start();
        return l;
    }

    @Test
    void theEventStreamWaitsForStarted() throws Exception {
        var log = new CopyOnWriteArrayList<Integer>();
        try (var l = sseServer(true, log)) {
            var c = OliviaDbClient.builder(List.of(URI.create("http://127.0.0.1:" + l.getLocalPort())))
                    .apiKey("k")
                    .build();
            try (var events = c.changeStream(List.of("Shelf/*"), "now")) {
                assertEquals("0", events.startPosition().orElseThrow());
                log.add(1);
                var e = events.next();
                assertEquals("1", e.id(), "started is not delivered as an event");
            }
        }
    }

    /** One Accept header, text/event-stream: with application/json beside it the server answers a JSON batch, not a stream. */
    @Test
    void theEventStreamRequestAsksForEventStreamsOnly() throws Exception {
        try (var l = sseServer(true, new CopyOnWriteArrayList<>())) {
            var c = OliviaDbClient.builder(List.of(URI.create("http://127.0.0.1:" + l.getLocalPort())))
                    .apiKey("k")
                    .build();
            try (var events = c.changeStream(List.of("Shelf/*"), "now")) {
                assertTrue(events.startConfirmed());
            }
        }
        var accepts = lastRequest
                .lines()
                .filter(x -> x.toLowerCase().startsWith("accept:"))
                .toList();
        assertEquals(1, accepts.size(), lastRequest);
        assertTrue(
                accepts.get(0).contains("text/event-stream") && !accepts.get(0).contains("json"), accepts.get(0));
    }

    @Test
    void anEventStreamWithoutStartedIsUnconfirmedAfterTheWait() throws Exception {
        try (var l = sseServer(false, new CopyOnWriteArrayList<>())) {
            var c = OliviaDbClient.builder(List.of(URI.create("http://127.0.0.1:" + l.getLocalPort())))
                    .apiKey("k")
                    .build();
            try (var events = c.changeStream(List.of("Shelf/*"), "now", Duration.ofMillis(100))) {
                assertTrue(events.startPosition().isEmpty());
                assertFalse(events.startConfirmed());
            }
        }
    }
}
