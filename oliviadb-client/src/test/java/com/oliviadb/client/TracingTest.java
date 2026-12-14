// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static com.oliviadb.client.NativeFailuresTest.frame;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#111: a W3C {@code traceparent} (Trace Context 3.2, {@code
 * 00-<32 hex>-<16 hex>-<2 hex>}) asked of a supplier for each request, sent as the HTTP header and as
 * the native request's {@code traceparent} parameter (spec {@code native-protocol.md} section 4).
 */
class TracingTest {
    private static final java.util.regex.Pattern SHAPE =
            java.util.regex.Pattern.compile("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");

    @Test
    void aNewTraceparentHasTheW3cShapeAndIsFresh() {
        assertTrue(SHAPE.matcher(OliviaDbClient.newTraceparent(true)).matches());
        assertTrue(OliviaDbClient.newTraceparent(true).endsWith("-01"));
        assertTrue(OliviaDbClient.newTraceparent(false).endsWith("-00"));
        assertNotEquals(OliviaDbClient.newTraceparent(false), OliviaDbClient.newTraceparent(false));
    }

    @Test
    void httpAsksTheSupplierForEachRequest() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            seen.add(String.valueOf(x.getRequestHeaders().getFirst("traceparent")));
            x.getRequestBody().readAllBytes();
            byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        try {
            AtomicInteger n = new AtomicInteger();
            var client = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .apiKey("k")
                    // The second request has no span: no header.
                    .traceparent(() -> n.incrementAndGet() == 2 ? null : OliviaDbClient.newTraceparent(true))
                    .build();
            client.request("GET", "/v1/x", null);
            client.request("GET", "/v1/x", null);
            client.request("GET", "/v1/x", null);
            assertEquals(3, seen.size());
            assertTrue(SHAPE.matcher(seen.get(0)).matches(), seen.get(0));
            assertEquals("null", seen.get(1));
            assertTrue(SHAPE.matcher(seen.get(2)).matches(), seen.get(2));
            assertNotEquals(seen.get(0), seen.get(2));
            // A fixed string still goes on every request.
            seen.clear();
            String fixed = OliviaDbClient.newTraceparent(false);
            var fixedClient = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .apiKey("k")
                    .traceparent(fixed)
                    .build();
            fixedClient.request("GET", "/v1/x", null);
            assertEquals(List.of(fixed), seen);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void nativeSendsItAsARequestParameter() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        try (var peer = new NativeExchangeTest.Peer((in, out) -> {
            for (int i = 0; i < 2; i++) {
                int len = in.readInt();
                byte[] f = new byte[len];
                in.readFully(f);
                bodies.add(new String(f, 6, len - 6, StandardCharsets.ISO_8859_1));
                byte[] json = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                byte[] answer = new byte[3 + json.length];
                answer[1] = (byte) 200;
                answer[2] = (byte) json.length;
                System.arraycopy(json, 0, answer, 3, json.length);
                out.write(frame(0x13, java.nio.ByteBuffer.wrap(f, 2, 4).getInt(), answer));
            }
        })) {
            String tp = OliviaDbClient.newTraceparent(false);
            NativeClient c = peer.connect().traceparent(() -> tp);
            c.batchGet(new ObjectMapper().readTree("{\"paths\":[]}"));
            assertEquals(0x12, bodies.get(0).charAt(0));
            assertTrue(bodies.get(0).contains("traceparent") && bodies.get(0).contains(tp), bodies.get(0));
            c.traceparent(null);
            c.txn(new ObjectMapper().readTree("{\"ops\":[]}"));
            assertFalse(bodies.get(1).contains("traceparent"), bodies.get(1));
            c.close();
        }
    }
}
