// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.dsl.V2Db;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * OliviaDB/oliviadb#969: a read sent as {@code POST} whose answer is lost wrote nothing, so it is
 * sent again like a {@code GET}. Which {@code POST} routes read is checked against the API
 * description of the server under test, so a new route has to be named as a read or a write.
 */
class ReadRoutesTest {
    /** The {@code POST} routes of the API description that change something. */
    static final List<String> WRITES = List.of(
            "/mcp",
            "/v1/admin/aggregates/erase",
            "/v1/admin/aggregates:erase",
            "/v1/admin/bulk/load",
            "/v1/admin/confirmations/{nonce}",
            "/v1/admin/memory/aliases",
            "/v1/admin/memory/aliases/remove",
            "/v1/admin/memory/index/purge",
            "/v1/admin/reorg",
            "/v1/admin/subjects/erase",
            "/v1/admin/subjects:erase",
            "/v1/aggregates/{path}",
            "/v1/memory/attributes",
            "/v1/memory/consolidate",
            "/v1/memory/episodes/retract",
            "/v1/memory/facts",
            "/v1/memory/facts/retract",
            "/v1/memory/feedback",
            "/v1/memory/remember",
            "/v1/proposals",
            "/v1/proposals/{id}/approve",
            "/v1/proposals/{id}/reject",
            "/v1/proposals/{id}/withdraw",
            "/v1/state/append",
            "/v1/state/delete",
            "/v1/state/put",
            "/v1/state/update",
            "/v1/swarm/claim",
            "/v1/swarm/heartbeat",
            "/v1/swarm/release",
            "/v1/txn",
            "/v1/watches",
            "/v1/feedback/",
            "/v1/memories/",
            "/v3/memories/add/");

    static final List<String> READS = List.of(
            "/v1/admin/subjects/export",
            "/v1/aggregates:batch-get",
            "/v1/aggregates:batchGet",
            "/v1/data/recall",
            "/v1/memory/episodes/list",
            "/v1/memory/expand",
            "/v1/memory/export",
            "/v1/memory/facts/list",
            "/v1/memory/query",
            "/v1/memory/read",
            "/v1/memory/recall",
            "/v1/memory/search",
            "/v1/search/Customer",
            "/v1/state/get",
            "/v1/state/get_many",
            "/v1/state/list",
            "/v1/state/namespaces",
            "/v1/state/search",
            "/v1/vector-search/doc_vec",
            "/v2/memories/",
            "/v2/memories/search/",
            "/v3/memories/",
            "/v3/memories/search/");

    /** A route template with its {@code {name}} segments filled in. */
    private static String concrete(String template) {
        return template.replaceAll("\\{\\w+}", "x");
    }

    /** {@code remember} is a write that is safe to send again only under a {@code step_id}. */
    private static boolean retrySafe(String template) {
        return OliviaDbClient.retrySafe("POST", concrete(template), Map.of());
    }

    @Test
    void everyReadIsSentAgainAndNoWriteIs() {
        for (String p : READS) {
            assertTrue(retrySafe(p), p);
            assertTrue(retrySafe(p + "?x=1"), p);
        }
        for (String p : WRITES) {
            assertFalse(retrySafe(p), p);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void everyPostRouteOfTheServerIsAReadOrAWrite() {
        try (OliviaDbClient c = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build()) {
            JsonNode paths = c.request("GET", "/v1/openapi.json", null).get("paths");
            paths.fieldNames().forEachRemaining(template -> {
                if (paths.get(template).has("post")) {
                    assertNotEquals(
                            retrySafe(template),
                            WRITES.contains(template),
                            template + ": a read in retrySafe or a write here, never both");
                }
            });
        }
    }

    /** OliviaDB/oliviadb#969 for the typed reads of API 2: one node drops the request, the other answers. */
    @Test
    void theReadsOfApi2AreSentAgain() throws Exception {
        com.oliviadb.client.v2.NodeKey key = new com.oliviadb.client.v2.NodeKey() {
            @Override
            public String tpath() {
                return "Customer";
            }

            @Override
            public com.fasterxml.jackson.databind.node.ObjectNode toWire() {
                return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                        .objectNode()
                        .put("id", "1");
            }
        };
        Function<JsonNode, JsonNode> read = v -> v;
        Map<String, Consumer<V2Db>> calls = Map.of(
                "get", db -> db.get(read, key),
                "getVersioned", db -> db.getVersioned(read, key),
                "getMany", db -> db.getMany(read, List.of(List.of(key))),
                "lookup", db -> db.lookup(read, "by_id", "1"),
                "outcome", db -> db.outcome("h"));
        for (var call : calls.entrySet()) {
            var down = new AtomicInteger();
            var up = new AtomicInteger();
            try (var a = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
                var drop = new Thread(() -> drop(a, down));
                drop.setDaemon(true);
                drop.start();
                HttpServer b = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                b.createContext("/", x -> {
                    x.getRequestBody().readAllBytes();
                    boolean caps = x.getRequestURI().getPath().equals("/v1/capabilities");
                    if (!caps) {
                        up.incrementAndGet();
                    }
                    byte[] body = "{\"features\":[\"txn.id\"]}".getBytes(StandardCharsets.UTF_8);
                    x.sendResponseHeaders(200, body.length);
                    x.getResponseBody().write(body);
                    x.close();
                });
                b.start();
                try (var c = OliviaDbClient.builder(List.of(
                                URI.create("http://127.0.0.1:" + a.getLocalPort()),
                                URI.create("http://127.0.0.1:" + b.getAddress().getPort())))
                        .apiKey("k")
                        .build()) {
                    try {
                        call.getValue().accept(new V2Db(c));
                    } catch (OliviaDbException e) {
                        assertFalse(e.type().contains("outcome-unknown"), call.getKey());
                    } catch (RuntimeException e) {
                        // The stand-in answer has no members of the real one.
                    }
                    assertEquals(1, up.get(), call.getKey());
                } finally {
                    b.stop(0);
                }
            }
        }
    }

    /** A node that takes each request and ends the connection without an answer; capabilities it answers. */
    private static void drop(ServerSocket server, AtomicInteger seen) {
        while (true) {
            try (var s = server.accept()) {
                var in = s.getInputStream();
                var head = new StringBuilder();
                for (int ch = in.read(); ch >= 0 && !head.toString().endsWith("\r\n\r\n"); ) {
                    head.append((char) ch);
                    if (!head.toString().endsWith("\r\n\r\n")) {
                        ch = in.read();
                    }
                }
                if (head.toString().contains("/v1/capabilities")) {
                    var body = "{\"features\":[\"txn.id\"]}";
                    s.getOutputStream()
                            .write(("HTTP/1.1 200 OK\r\nconnection: close\r\ncontent-length: " + body.length()
                                            + "\r\n\r\n" + body)
                                    .getBytes(StandardCharsets.UTF_8));
                } else {
                    seen.incrementAndGet();
                }
            } catch (IOException e) {
                return;
            }
        }
    }
}
