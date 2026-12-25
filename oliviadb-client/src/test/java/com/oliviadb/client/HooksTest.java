// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The retry and reconnect hooks (OliviaDB/oliviadb#111). What is sent again is what the client's
 * retry contract says: an answer the server marks {@code retryable} (spec network-api, problem
 * documents), and a connect that fails.
 */
class HooksTest {
    @Test
    void onRetryHearsEachResendWithItsCauseAndAHookThatThrowsChangesNothing() throws Exception {
        AtomicInteger n = new AtomicInteger();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean fail = n.getAndIncrement() < 2;
            byte[] b = (fail ? "{\"status\":503,\"type\":\"unavailable\",\"retryable\":true}" : "{\"ok\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.getResponseHeaders().add("retry-after", "0");
            x.sendResponseHeaders(fail ? 503 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        try {
            List<RetryEvent> seen = new CopyOnWriteArrayList<>();
            OliviaDbClient c = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                    .apiKey("k")
                    .onRetry(e -> {
                        throw new IllegalStateException("hook");
                    })
                    .onRetry(seen::add)
                    .build();
            c.request("GET", "/v1/aggregates/Customer/C1", null);
            assertEquals(2, seen.size());
            assertEquals(List.of(1, 2), seen.stream().map(RetryEvent::attempt).toList());
            assertEquals("GET", seen.get(0).method());
            assertEquals("/v1/aggregates/Customer/{key}", seen.get(0).pathTemplate());
            assertInstanceOf(OliviaDbException.class, seen.get(0).error());
        } finally {
            s.stop(0);
        }
    }

    @Test
    void thePathTemplateHasNoKeys() {
        assertEquals(
                "/v1/aggregates/Customer/{key}/Account/{key}",
                RetryEvent.pathTemplate("/v1/aggregates/Customer/C1/Account/A2~02"));
        assertEquals("/Customer/{key}", RetryEvent.pathTemplate("/Customer/C1?limit=5"));
        assertEquals("/v1/aggregates/Customer", RetryEvent.pathTemplate("/v1/aggregates/Customer"));
        assertEquals("/v1/memory/{...}", RetryEvent.pathTemplate("/v1/memory/threads/t-42/facts"));
        assertEquals("/v1/lookup/by_email/{...}", RetryEvent.pathTemplate("/v1/lookup/by_email/ann@example.com"));
    }

    @Test
    void onReconnectHearsAConnectThatFailed() {
        List<ReconnectEvent> seen = new ArrayList<>();
        NativePool pool = NativePool.of(
                        () -> {
                            throw new UncheckedIOException(new IOException("down"));
                        },
                        1)
                .retry(java.time.Duration.ZERO, 0)
                .onReconnect(e -> {
                    throw new IllegalStateException("hook");
                })
                .onReconnect(seen::add);
        assertThrows(OliviaDbException.class, () -> pool.get("Shelf/x", java.util.Map.of()));
        assertEquals(1, seen.size());
        assertEquals(0, seen.get(0).slot());
        assertFalse(seen.get(0).connected());
    }
}
