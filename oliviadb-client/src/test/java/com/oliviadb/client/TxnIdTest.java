// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Transaction handles (spec {@code native-protocol.md} 4.15) against a server written here: what is sent
 * with and without the capability {@code txn.id}, a fresh handle per write, its place, the handle of an
 * unknown outcome and the lookup. The route vector is worked out from the format by hand.
 */
class TxnIdTest {
    private record Seen(String path, String header, JsonNode body) {}

    private static final class Fake implements AutoCloseable {
        final List<Seen> seen = new ArrayList<>();
        int asked;
        final HttpServer server;
        final OliviaDbClient client;

        Fake(String features, boolean loseWrites) throws Exception {
            this(features, loseWrites, 200);
        }

        /** {@code capsStatus} 0: the capabilities are not answered in time. */
        Fake(String features, boolean loseWrites, int capsStatus) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", x -> {
                byte[] raw = x.getRequestBody().readAllBytes();
                JsonNode body =
                        OliviaDbClient.JSON.readTree(raw.length == 0 ? "{}".getBytes(StandardCharsets.UTF_8) : raw);
                String path = x.getRequestURI().toString();
                String answer;
                int status = 200;
                if ("/v1/capabilities".equals(path)) {
                    asked++;
                    if (capsStatus == 0) {
                        return;
                    }
                    status = capsStatus;
                    answer = "{\"features\":[" + features + "],\"limits\":{}}";
                } else {
                    seen.add(new Seen(path, x.getRequestHeaders().getFirst("OliviaDB-Txn-Id"), body));
                    if (body.has("lookup")) {
                        answer = "{\"txn_id\":" + body.get("txn_id") + ",\"state\":\"never\"}";
                    } else if (loseWrites) {
                        x.close();
                        return;
                    } else {
                        answer = "{\"version\":\"1\",\"results\":[]}";
                    }
                }
                byte[] out = answer.getBytes(StandardCharsets.UTF_8);
                x.getResponseHeaders().add("content-type", "application/json");
                x.sendResponseHeaders(status, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
            client = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .apiKey("k")
                    .retries(0)
                    .retryFor(Duration.ZERO)
                    .build();
        }

        URI uri() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        @Override
        public void close() {
            client.close();
            server.stop(0);
        }
    }

    private static String route(String handle) {
        byte[] raw = Base64.getUrlDecoder().decode(handle);
        assertEquals(1, raw[0]);
        assertFalse(handle.contains("="));
        return new String(Arrays.copyOfRange(raw, 17, raw.length), StandardCharsets.UTF_8);
    }

    private static Map<String, Object> ops() {
        return Map.of("ops", List.of(Map.of("op", "insert", "path", "Shop/c1/Line/+")));
    }

    @Test
    void formatAndRoute() {
        assertEquals("/Shop/c1", route(TxnId.create("Shop/c1/Line/1")));
        assertEquals(23, TxnId.create().length());
        assertNotEquals(TxnId.create("Shop/c1"), TxnId.create("Shop/c1"));
        assertEquals("/Shop/c2", TxnId.route(List.of("Shop/+", "Shop/$a/Line/1", "Shop/c2")));
        assertEquals("", TxnId.route(List.of("Shop")));
        assertEquals("", TxnId.route(List.of("Shop/*")));
        assertEquals("/Shop/a%2Fb", TxnId.route(List.of("/Shop/a%2Fb/Line")));
        assertEquals("", TxnId.route(List.of("Shop/" + "x".repeat(2043))));
    }

    @Test
    void withoutTheCapabilityNothingIsSent() throws Exception {
        try (Fake f = new Fake("\"txn.conditions\"", false)) {
            f.client.request("POST", "/v1/txn", ops());
            f.client.request("PATCH", "/v1/aggregates/Shop/c1", Map.of("fields", Map.of()));
            for (Seen s : f.seen) {
                assertEquals(null, s.header());
                assertFalse(s.body().has("txn_id"));
            }
            assertEquals(1, f.asked);
            assertThrows(OliviaDbException.NotSupportedException.class, () -> f.client.outcome(TxnId.create()));
            assertThrows(
                    OliviaDbException.NotSupportedException.class,
                    () -> f.client.requestHandled("PATCH", "/v1/aggregates/Shop/c1", Map.of(), TxnId.create()));
            assertEquals(2, f.seen.size());
        }
    }

    @Test
    void aFreshHandlePerWriteInItsPlace() throws Exception {
        try (Fake f = new Fake("\"txn.id\"", false)) {
            f.client.request("POST", "/v1/txn", ops());
            f.client.request("POST", "/v1/txn", ops());
            f.client.request("DELETE", "/v1/aggregates/Shop/c1/Line/1", Map.of());
            f.client.requestKeyed("PATCH", "/v1/aggregates/Shop/c1", Map.of(), "k2");
            String a = f.seen.get(0).body().path("txn_id").asText();
            assertNotEquals(a, f.seen.get(1).body().path("txn_id").asText());
            assertEquals("/Shop/c1", route(a));
            assertEquals("/Shop/c1", route(f.seen.get(2).header()));
            assertEquals(null, f.seen.get(3).header());
            f.seen.forEach(s -> assertFalse(s.path().contains(a)));
            assertEquals("never", f.client.outcome(a).path("state").asText());
            Seen last = f.seen.get(f.seen.size() - 1);
            assertTrue(last.body().path("lookup").asBoolean());
            assertEquals(a, last.body().path("txn_id").asText());
        }
    }

    @Test
    void aLostAnswerCarriesTheHandle() throws Exception {
        try (Fake f = new Fake("\"txn.id\"", true)) {
            var one = assertThrows(
                    OliviaDbException.OutcomeUnknownException.class, () -> f.client.request("POST", "/v1/txn", ops()));
            assertEquals(
                    f.seen.get(0).body().path("txn_id").asText(), one.txnId().orElseThrow());
            var two = assertThrows(
                    OliviaDbException.OutcomeUnknownException.class,
                    () -> f.client.request("PATCH", "/v1/aggregates/Shop/c1", Map.of()));
            assertEquals(f.seen.get(f.seen.size() - 1).header(), two.txnId().orElseThrow());
            assertNotEquals(one.txnId(), two.txnId());
        }
    }

    @Test
    void theCapabilitiesNeverFailOrHoldAWrite() throws Exception {
        for (int status : new int[] {401, 403, 404, 500, 503, 0}) {
            try (Fake f = new Fake("\"txn.id\"", false, status)) {
                long t0 = System.nanoTime();
                f.client.request("POST", "/v1/txn", ops());
                f.client.request("PATCH", "/v1/aggregates/Shop/c1", Map.of());
                assertTrue(System.nanoTime() - t0 < Duration.ofSeconds(4).toNanos(), "status " + status);
                assertEquals(1, f.asked, "status " + status);
                assertFalse(f.seen.get(0).body().has("txn_id"));
                assertEquals(null, f.seen.get(1).header());
                // A handle the caller stored is never dropped: the write is refused, not sent.
                assertThrows(OliviaDbException.class, () -> f.client.outcome(TxnId.create()));
                assertEquals(2, f.seen.size());
            }
        }
    }

    @Test
    void aNodeWithoutTheCapabilityNeverGetsTheMember() throws Exception {
        // A pair in a rolling upgrade: one node knows the capability, the other does not.
        try (Fake newer = new Fake("\"txn.id\"", false);
                Fake older = new Fake("\"txn.conditions\"", false);
                OliviaDbClient pair = OliviaDbClient.builder(List.of(older.uri(), newer.uri()))
                        .apiKey("k")
                        .build()) {
            pair.request("POST", "/v1/txn", ops());
            pair.request("DELETE", "/v1/aggregates/Shop/c1", Map.of());
            assertFalse(older.seen.get(0).body().has("txn_id"));
            assertEquals(null, older.seen.get(1).header());
            assertEquals(0, newer.asked);
        }
    }
}
