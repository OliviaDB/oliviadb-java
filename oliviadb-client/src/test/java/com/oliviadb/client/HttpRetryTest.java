// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * What the HTTP client sends again to the next node, and what it reports (issues 39, 40). The
 * nodes are stubs of the JDK's HTTP server: one that takes a request and does not answer in time,
 * one that counts what reaches it.
 */
class HttpRetryTest {
    private final List<HttpServer> servers = new java.util.ArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(s -> s.stop(0));
    }

    /** A node; answers after {@code delayMs}; counts the requests it gets in {@code seen}. */
    private URI node(AtomicInteger seen, long delayMs, String answer) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/", x -> {
            seen.incrementAndGet();
            x.getRequestBody().readAllBytes();
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                return;
            }
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            try {
                x.getResponseHeaders().add("content-type", "application/json");
                x.sendResponseHeaders(200, b.length);
                x.getResponseBody().write(b);
            } catch (IOException e) {
                // the client gave up
            }
            x.close();
        });
        s.start();
        servers.add(s);
        return URI.create("http://127.0.0.1:" + s.getAddress().getPort());
    }

    private static URI refused() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            return URI.create("http://127.0.0.1:" + s.getLocalPort());
        }
    }

    private static OliviaDbClient client(List<URI> nodes) {
        return OliviaDbClient.builder(nodes)
                .apiKey("k")
                .timeout(Duration.ofMillis(300))
                .retries(1)
                .build();
    }

    @Test
    void aWriteThatTimedOutIsNotSentToTheNextNode() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), node(other, 0, "{}")));
        OliviaDbException e = assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> c.request("PATCH", "/v1/aggregates/Account/A-1", Map.of("add", Map.of("balance", "100.00"))));
        assertEquals(504, e.status());
        assertInstanceOf(java.net.http.HttpTimeoutException.class, e.getCause());
        assertEquals(1, slow.get());
        assertEquals(0, other.get(), "the write must not be sent again");
    }

    @Test
    void aTransactionThatTimedOutIsNotSentAgain() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), node(other, 0, "{}")));
        assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> c.request("POST", "/v1/txn", Map.of("ops", List.of())));
        assertEquals(0, other.get());
    }

    @Test
    void aReadThatTimedOutGoesToTheNextNode() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), node(other, 0, "{\"ok\":true}")));
        assertTrue(
                c.request("GET", "/v1/aggregates/Account/A-1", null).path("ok").asBoolean());
        assertEquals(1, other.get());
    }

    @Test
    void aWriteWhoseConnectionWasRefusedGoesToTheNextNode() throws Exception {
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(refused(), node(other, 0, "{\"ok\":true}")));
        assertTrue(c.request("POST", "/v1/txn", Map.of("ops", List.of()))
                .path("ok")
                .asBoolean());
        assertEquals(1, other.get());
    }

    @Test
    void rememberWithAStepIdIsIdempotentAndIsSentAgain() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), node(other, 0, "{\"ok\":true}")));
        assertTrue(c.remember("t", "text", "step-1", List.of(), List.of())
                .path("ok")
                .asBoolean());
        assertEquals(1, other.get());
        // without a step id the server has nothing to deduplicate by
        AtomicInteger slow2 = new AtomicInteger();
        AtomicInteger other2 = new AtomicInteger();
        OliviaDbClient d = client(List.of(node(slow2, 1500, "{}"), node(other2, 0, "{}")));
        assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> d.remember("t", "text", null, List.of(), List.of()));
        assertEquals(0, other2.get());
    }

    @Test
    void oneNodeTransportFailuresAreOliviaDbExceptions() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}")));
        OliviaDbException w = assertThrows(
                OliviaDbException.OutcomeUnknownException.class, () -> c.request("POST", "/v1/txn", Map.of()));
        assertEquals(504, w.status());
        OliviaDbException r =
                assertThrows(OliviaDbException.UnavailableException.class, () -> c.request("GET", "/v1/x", null));
        assertEquals(503, r.status());
        OliviaDbClient down = client(List.of(refused()));
        OliviaDbException d = assertThrows(
                OliviaDbException.UnavailableException.class, () -> down.request("POST", "/v1/txn", Map.of()));
        assertTrue(d.retryable());
    }

    @Test
    void whichRequestsAreSafeToSendAgain() {
        assertTrue(OliviaDbClient.retrySafe("GET", "/v1/aggregates/A/1", null));
        assertTrue(OliviaDbClient.retrySafe("POST", "/v1/search/Account", null));
        assertTrue(OliviaDbClient.retrySafe("POST", "/v1/memory/recall", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/txn", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/aggregates/A", null));
        assertFalse(OliviaDbClient.retrySafe("PATCH", "/v1/aggregates/A/1", null));
        assertFalse(OliviaDbClient.retrySafe("DELETE", "/v1/aggregates/A/1", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/state/put", null));
    }
}
