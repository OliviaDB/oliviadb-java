// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Regression tests for #942 (StatePut options record) and #957 (non-retryable closed native errors). */
class StatePutAndClosedClientTest {

    @Test
    void statePutOptionsSendExpectedRevisionWithoutConfusingWithTtl() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/v1/state/put", ex -> {
            seen.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = "{\"revision\":4}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        srv.start();
        try {
            var opt = StatePut.expectedRevision(999L);
            assertNull(opt.ttlMs());
            assertEquals(999L, opt.expectedRevision());
            var withTtl = opt.withTtlMs(5000L);
            assertEquals(5000L, withTtl.ttlMs());
            assertEquals(999L, withTtl.expectedRevision());

            var client = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + srv.getAddress().getPort()))
                    .apiKey("k")
                    .build();
            long rev = client.statePut(List.of("ns"), "k1", Map.of("x", 1), StatePut.expectedRevision(999L));
            assertEquals(4L, rev);
            assertTrue(seen.get().contains("\"expected_revision\":999"), seen.get());
            assertFalse(seen.get().contains("ttl_ms"), seen.get());
        } finally {
            srv.stop(0);
        }
    }

    @Test
    void closedPoolAndClosedConnectionAreNotRetryable() {
        var pool = NativePool.tcp(List.of("127.0.0.1:1"), "token", "k", 2);
        pool.close();
        var ex = assertThrows(OliviaDbException.UnavailableException.class, () -> pool.get("Shelf/s1", Map.of()));
        assertFalse(ex.retryable(), () -> "closed pool must not be retryable: " + ex.getMessage());

        var closedErr = OliviaDbException.unavailableClosed(
                "the connection is closed: reset; connect again (or use NativePool)", null);
        assertFalse(closedErr.retryable());
        assertTrue(closedErr instanceof OliviaDbException.ConnectionClosedException);
        assertTrue(closedErr.getMessage().contains("NativePool"));
    }
}
