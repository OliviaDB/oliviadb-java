// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A change stream never ends by itself (OliviaDB/oliviadb#1167): an answer that a proxy ends cleanly is a lost stream
 * too. The server here is a socket that sends the {@code started} event and closes.
 */
class ChangeEventsEndTest {
    @Test
    void anAnswerThatEndsIsALostStream() throws Exception {
        try (var listen = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            var server = new Thread(() -> {
                try (Socket s = listen.accept()) {
                    var head = new StringBuilder();
                    while (head.indexOf("\r\n\r\n") < 0) {
                        head.append((char) s.getInputStream().read());
                    }
                    s.getOutputStream()
                            .write(("HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n"
                                            + "event: started\ndata: {\"position\": \"p1\"}\n\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                } catch (java.io.IOException closed) {
                    // the test is over
                }
            });
            server.setDaemon(true);
            server.start();
            var url = URI.create("http://127.0.0.1:" + listen.getLocalPort());
            try (var client = OliviaDbClient.builder(url).apiKey("k").build();
                    var stream = client.changeStream(List.of("Box/*"), "now", Duration.ofSeconds(10))) {
                var lost = assertThrows(OliviaDbException.UnavailableException.class, stream::hasNext);
                assertTrue(lost.retryable());
                assertFalse(stream.hasNext());
            }
        }
    }

    /** One event in a chunked answer, then the connection closes: inside the answer, or after its last chunk. */
    private static void watchStream(boolean whole, java.util.function.Consumer<OliviaDbClient> body) throws Exception {
        try (var listen = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            var server = new Thread(() -> {
                try (Socket s = listen.accept()) {
                    var head = new StringBuilder();
                    while (head.indexOf("\r\n\r\n") < 0) {
                        head.append((char) s.getInputStream().read());
                    }
                    var event = "id: p1\ndata: {\"path\": \"Box/a\"}\n\n";
                    s.getOutputStream()
                            .write(
                                    ("HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\ntransfer-encoding: chunked\r\n"
                                                    + "connection: close\r\n\r\n" + Integer.toHexString(event.length())
                                                    + "\r\n"
                                                    + event + "\r\n" + (whole ? "0\r\n\r\n" : ""))
                                            .getBytes(StandardCharsets.US_ASCII));
                } catch (java.io.IOException closed) {
                    // the test is over
                }
            });
            server.setDaemon(true);
            server.start();
            var url = URI.create("http://127.0.0.1:" + listen.getLocalPort());
            try (var client = OliviaDbClient.builder(url).apiKey("k").build()) {
                body.accept(client);
            }
        }
    }

    @Test
    void cutWatchEventsAreARetryableUnavailable() throws Exception {
        watchStream(false, client -> {
            var seen = new java.util.ArrayList<String>();
            var lost = assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> client.events("w", null, e -> seen.add(e.id())));
            assertTrue(lost.retryable(), lost.toString());
            assertTrue(seen.equals(List.of("p1")), seen.toString());
        });
    }

    @Test
    void watchEventsEndWhenTheServerEndsTheAnswer() throws Exception {
        // The server ends the answer when it no longer has the watch.
        watchStream(true, client -> client.events("w", null, e -> true));
    }
}
