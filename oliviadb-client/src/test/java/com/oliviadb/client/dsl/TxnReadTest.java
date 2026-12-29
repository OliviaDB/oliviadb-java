// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Spec {@code sdk-dsl.md} 3 ({@code t.read}, {@code txnResult}) and {@code schema.md} 6.4 ({@code lookup:
 * true}). The server's answers are written from the spec. OliviaDB/oliviadb#351, #322.
 */
class TxnReadTest {
    record Account() {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "sha256:00")
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account());

    record AccountPath(Path path) implements NodePath<Account>, CanGet, CanDelete {
        @Override
        public ModelType<Account> type() {
            return ACCOUNT;
        }
    }

    private interface Body {
        void run(Db db, List<JsonNode> sent) throws Exception;
    }

    /** Runs {@code body} against a server that answers each {@code POST /v1/txn} in turn. */
    private static void serve(Body body, Map.Entry<Integer, String>... answers) throws Exception {
        serveWith("\"txn.idempotency\",\"txn.idempotency-lookup\"", body, answers);
    }

    /** As {@link #serve}, a server that lists these capabilities. */
    @SafeVarargs
    private static void serveWith(String features, Body body, Map.Entry<Integer, String>... answers) throws Exception {
        Queue<Map.Entry<Integer, String>> txn = new ArrayDeque<>(List.of(answers));
        List<JsonNode> sent = new ArrayList<>();
        AtomicInteger version = new AtomicInteger(6);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/capabilities", x -> {
            byte[] out = ("{\"features\":[" + features + "]}").getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.createContext("/", x -> {
            byte[] request = x.getRequestBody().readAllBytes();
            int status = 200;
            String answer;
            if (x.getRequestURI().getPath().endsWith("/v1/txn")) {
                sent.add(new ObjectMapper().readTree(request));
                var next = txn.remove();
                status = next.getKey();
                answer = next.getValue();
            } else {
                // Each read finds the node one version newer: somebody else keeps writing it.
                answer = "{\"type\":\"Account\",\"path\":\"Account/A1\",\"layout\":\"sha256:00\",\"version\":"
                        + version.incrementAndGet() + ",\"fields\":{\"balance\":1}}";
            }
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        try (var client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .retryFor(java.time.Duration.ZERO)
                .build()) {
            body.run(new Db(client), sent);
        } finally {
            server.stop(0);
        }
    }

    private static final AccountPath A1 = new AccountPath(Path.root("Account").key("A1"));

    private static String problem(String type, boolean retryable) {
        return "{\"type\":\"https://olivia-db.com/problems/" + type + "\",\"retryable\":" + retryable + "}";
    }

    @Test
    @SuppressWarnings("unchecked")
    void aReadAddsItsConditionAndARefusedRunIsRunAgain() throws Exception {
        serve(
                (db, sent) -> {
                    db.txn(t -> {
                        t.read(A1);
                        t.delete(A1);
                    });
                    assertEquals(
                            "{\"op\":\"unchanged\",\"path\":\"Account/A1\",\"since\":7}",
                            sent.get(0).path("ops").get(0).toString());
                    assertEquals(8, sent.get(1).path("ops").get(0).path("since").asInt());
                },
                Map.entry(412, problem("precondition-failed", false)),
                Map.entry(200, "{\"version\":9,\"results\":[{\"op\":\"delete\"}]}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aVersionTheRunDidNotReadIsRefusedWithoutASecondRun() throws Exception {
        // OliviaDB/oliviadb#351: it is as stale in the next run, and the function has side effects.
        AtomicInteger runs = new AtomicInteger();
        serve(
                (db, sent) -> {
                    assertThrows(
                            OliviaDbException.PreconditionFailedException.class,
                            () -> db.txn(t -> {
                                runs.incrementAndGet();
                                t.unchangedSince(A1, 3);
                                t.read(A1);
                            }));
                    assertEquals(1, runs.get());
                    assertEquals(1, sent.size());
                },
                Map.entry(
                        412,
                        "{\"type\":\"https://olivia-db.com/problems/precondition-failed\",\"reason\":\"changed\",\"op_index\":0}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aServerWithoutTheLookupIsNotSupportedWhateverItAnswers() throws Exception {
        // OliviaDB/oliviadb#1193. What a 0.6.13 server (recorded from the release binary) and a 0.6.5
        // server answer, and what each lists: no "txn.idempotency-lookup".
        for (String detail : new String[] {
            "unknown member \\\"lookup\\\" of a transaction (it takes: ops, idempotency_key)", "ops: an array"
        }) {
            serveWith(
                    "\"txn.idempotency\",\"txn.returning\"",
                    (db, sent) -> {
                        var e = assertThrows(OliviaDbException.NotSupportedException.class, () -> db.txnResult("k"));
                        assertTrue(e.getMessage().contains("txn.idempotency-lookup"), e.getMessage());
                        var async = assertThrows(
                                java.util.concurrent.ExecutionException.class,
                                () -> db.txnResultAsync("k").get(5, java.util.concurrent.TimeUnit.SECONDS));
                        assertEquals(
                                OliviaDbException.NotSupportedException.class,
                                async.getCause().getClass());
                    },
                    Map.entry(422, "{\"detail\":\"" + detail + "\"}"),
                    Map.entry(422, "{\"detail\":\"" + detail + "\"}"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRefusalOfAServerWithTheLookupStands() throws Exception {
        serve(
                (db, sent) -> {
                    var other = assertThrows(OliviaDbException.InvalidRequestException.class, () -> db.txnResult("k"));
                    assertEquals(OliviaDbException.InvalidRequestException.class, other.getClass());
                },
                Map.entry(422, "{\"detail\":\"idempotency_key: the profile keeps no result\"}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theAsyncFormRunsAgainAfterARefusedReadAndGivesThatRunsValue() throws Exception {
        serve(
                (db, sent) -> {
                    var done = db.txnValueAsync(t -> {
                                t.read(A1);
                                return "run " + t.attempt();
                            })
                            .get(5, java.util.concurrent.TimeUnit.SECONDS);
                    assertEquals("run 2", done.value());
                    assertEquals(2, sent.size());
                },
                Map.entry(412, problem("precondition-failed", false)),
                Map.entry(200, "{\"version\":9,\"results\":[]}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theResultOfAKeyIsAskedForWithoutWriting() throws Exception {
        serve(
                (db, sent) -> {
                    assertEquals(true, db.txnResult("pay-1").orElseThrow().replayed());
                    assertTrue(db.txnResult("pay-2").isEmpty());
                    var busy = assertThrows(OliviaDbException.ConflictException.class, () -> db.txnResult("pay-3"));
                    assertTrue(busy.retryable());
                    assertEquals(
                            "{\"idempotency_key\":\"pay-1\",\"lookup\":true}",
                            sent.get(0).toString());
                    assertThrows(IllegalArgumentException.class, () -> db.txnResult(""));
                    assertTrue(db.txnResultAsync("pay-4").get().isEmpty());
                },
                Map.entry(200, "{\"version\":8,\"results\":[{\"op\":\"delete\"}],\"replayed\":true}"),
                Map.entry(404, problem("not-found", false)),
                Map.entry(409, problem("in-progress", true)),
                Map.entry(404, problem("not-found", false)));
    }
}
