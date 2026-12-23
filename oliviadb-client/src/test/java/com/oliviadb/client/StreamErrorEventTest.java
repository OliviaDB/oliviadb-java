// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The server's {@code error} event, with which it ends a stream (a drain at SIGTERM, a credential that
 * no longer authenticates), is the client's exception and never a change (OliviaDB/oliviadb#939).
 */
class StreamErrorEventTest {
    private static final String STREAM = "event: started\ndata: {\"position\":\"p0\"}\n\n"
            + "id: p1\ndata: {\"path\":\"Shelf/a\"}\n\n"
            + "event: error\ndata: {\"title\":\"shutting down\",\"status\":503,\"retryable\":true}\n\n";

    private static HttpServer server() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/", x -> {
            x.getResponseHeaders().set("content-type", "text/event-stream");
            x.sendResponseHeaders(200, 0);
            x.getResponseBody().write(STREAM.getBytes(StandardCharsets.UTF_8));
            x.close();
        });
        s.start();
        return s;
    }

    private static OliviaDbClient client(HttpServer s) {
        return OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                .apiKey("k")
                .build();
    }

    @Test
    void theChangeStreamEndsWithARetryableError() throws Exception {
        HttpServer s = server();
        try (var changes = client(s).changeStream(List.of("Shelf/*"), "start")) {
            assertEquals("p1", changes.next().id());
            var e = assertThrows(OliviaDbException.UnavailableException.class, changes::hasNext);
            assertTrue(e.retryable());
            assertFalse(changes.hasNext());
        } finally {
            s.stop(0);
        }
    }

    @Test
    void theEventsOfAWatchEndTheSameWay() throws Exception {
        HttpServer s = server();
        try {
            var seen = new ArrayList<String>();
            assertThrows(
                    OliviaDbException.UnavailableException.class,
                    () -> client(s).events("w", null, e -> {
                        seen.add(e.data().path("path").asText("started"));
                        return true;
                    }));
            assertEquals(List.of("started", "Shelf/a"), seen);
        } finally {
            s.stop(0);
        }
    }
}
