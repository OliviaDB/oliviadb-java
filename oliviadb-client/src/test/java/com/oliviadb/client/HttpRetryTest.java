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
        com.oliviadb.client.TestServers.noCapabilities(s);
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

    /**
     * OliviaDB/oliviadb#114: {@code find} is {@code GET /v1/find/{type}?by=..&key=..}, the type's slashes
     * kept, each key part percent-encoded to be joined by a comma and the whole once more as a query value.
     */
    @Test
    void findIsAGetOfTheTypeWithByAndKey() throws Exception {
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(s);
        s.createContext("/", x -> {
            seen.add(x.getRequestMethod() + " " + x.getRequestURI().getRawPath() + "?"
                    + x.getRequestURI().getRawQuery());
            byte[] b = "{\"index\":\"i\",\"results\":[]}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        servers.add(s);
        var c = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                .token("t")
                .build();
        assertEquals(
                "i",
                c.find("Shelf/Book", List.of("isbn", "ed"), List.of("a,b", "2"), java.util.Map.of("limit", "5"))
                        .path("index")
                        .asText());
        assertEquals(List.of("GET /v1/find/Shelf/Book?by=isbn%2Ced&key=a%252Cb%2C2&limit=5"), seen);
        assertThrows(
                IllegalArgumentException.class,
                () -> c.find("Shelf", List.of("a", "b"), List.of("1"), java.util.Map.of()));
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
    void aFailoverThatTakesLongerThanThreeRoundsIsWaitedFor() throws Exception {
        // Issue 158: the primary is dead, the standby answers 503 retryable naming it until it is
        // promoted; the count of three retries gave up before that.
        URI dead = refused();
        java.util.concurrent.atomic.AtomicLong okAt = new java.util.concurrent.atomic.AtomicLong(
                System.nanoTime() + Duration.ofMillis(1500).toNanos());
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(s);
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean up = System.nanoTime() - okAt.get() >= 0;
            byte[] b = (up ? "{\"ok\":true}" : "{\"status\":503,\"type\":\"unavailable\",\"retryable\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            if (!up) {
                x.getResponseHeaders().add("oliviadb-primary", dead.toString());
                x.getResponseHeaders().add("retry-after", "0");
            }
            x.sendResponseHeaders(up ? 200 : 503, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        servers.add(s);
        URI standby = URI.create("http://127.0.0.1:" + s.getAddress().getPort());
        OliviaDbClient c = OliviaDbClient.builder(List.of(dead, standby))
                .apiKey("k")
                .timeout(Duration.ofSeconds(2))
                .retries(3)
                .build();
        assertTrue(c.request("GET", "/v1/x", null).path("ok").asBoolean());
        // retryFor(0) is the count alone, which gives up first.
        OliviaDbClient counted = OliviaDbClient.builder(List.of(dead, standby))
                .apiKey("k")
                .timeout(Duration.ofSeconds(2))
                .retries(1)
                .retryFor(Duration.ZERO)
                .build();
        okAt.set(System.nanoTime() + Duration.ofMillis(1500).toNanos());
        assertThrows(OliviaDbException.UnavailableException.class, () -> counted.request("GET", "/v1/x", null));
    }

    @Test
    void aTransactionThatTimedOutIsNotSentAgain() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), node(other, 0, "{}")));
        var answer = c.requestAsync("POST", "/v1/txn", Map.of("ops", List.of()));
        var failure = assertThrows(
                java.util.concurrent.ExecutionException.class,
                () -> answer.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertInstanceOf(OliviaDbException.OutcomeUnknownException.class, failure.getCause());
        assertEquals(1, slow.get());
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

    // OliviaDB/oliviadb#659: a remember with a step id that was sent and got no answer may have committed.
    @Test
    void aSentRememberWithoutAnswerIsAnUnknownOutcomeNotUnavailable() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}")));
        assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> c.remember("t", "text", "step-1", List.of(), List.of()));
    }

    // The owner's re-check of 659: with several nodes the first got the remember and lost the answer, the next
    // one is down. The call may have been applied: the last attempt's "never sent" does not undo that.
    @Test
    void aRememberSentToAFirstNodeThenRefusedBySecondIsAnUnknownOutcome() throws Exception {
        AtomicInteger slow = new AtomicInteger();
        OliviaDbClient c = client(List.of(node(slow, 1500, "{}"), refused()));
        assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> c.remember("t", "text", "step-2", List.of(), List.of()));
        // A read in the same position was surely not applied.
        assertThrows(OliviaDbException.UnavailableException.class, () -> c.request("GET", "/v1/x", null));
    }

    @Test
    void aHandshakeTheServerEndedIsNotACertificateProblem() {
        var reset = new javax.net.ssl.SSLHandshakeException("Remote host terminated the handshake");
        OliviaDbException e = OliviaDbException.unavailable("POST /v1/x: SSLHandshakeException", reset);
        assertTrue(e.retryable());
        assertFalse(e.getMessage().contains("certificate is not trusted"), e.getMessage());
        var trust = new javax.net.ssl.SSLHandshakeException(
                "PKIX path building failed: unable to find valid certification path");
        assertTrue(OliviaDbException.unavailable("x", trust).getMessage().contains("certificate is not trusted"));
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
        assertTrue(OliviaDbClient.retrySafe("POST", "/v1/aggregates:batchGet", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/txn", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/aggregates/A", null));
        assertFalse(OliviaDbClient.retrySafe("PATCH", "/v1/aggregates/A/1", null));
        assertFalse(OliviaDbClient.retrySafe("DELETE", "/v1/aggregates/A/1", null));
        assertFalse(OliviaDbClient.retrySafe("POST", "/v1/state/put", null));
    }

    /**
     * OliviaDB/oliviadb#319: a 429 carries {@code Retry-After} in whole seconds (at least 1) and the exact
     * wait in {@code retry-after-ms}; the client waits the exact time, not a second.
     */
    @Test
    void aRateLimitedRequestWaitsTheExactRetryAfterMs() throws Exception {
        AtomicInteger seen = new AtomicInteger();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(s);
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean limited = seen.incrementAndGet() == 1;
            byte[] b = (limited ? "{\"status\":429,\"type\":\"rate-limited\",\"retryable\":true}" : "{\"ok\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            if (limited) {
                x.getResponseHeaders().add("retry-after", "1");
                x.getResponseHeaders().add("retry-after-ms", "30");
            }
            x.sendResponseHeaders(limited ? 429 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        servers.add(s);
        List<Long> waits = new java.util.concurrent.CopyOnWriteArrayList<>();
        OliviaDbClient c = OliviaDbClient.builder(
                        List.of(URI.create("http://127.0.0.1:" + s.getAddress().getPort())))
                .apiKey("k")
                .timeout(Duration.ofSeconds(2))
                .retries(2)
                .onRetry(e -> waits.add(e.delay().toMillis()))
                .build();
        long t0 = System.nanoTime();
        assertTrue(c.request("GET", "/v1/x", null).path("ok").asBoolean());
        assertEquals(List.of(30L), waits);
        assertTrue(Duration.ofNanos(System.nanoTime() - t0).toMillis() < 900, "slept the whole second");
    }
}
