// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.AsyncV2Db;
import com.oliviadb.client.dsl.V2Db;
import com.oliviadb.client.dsl.V2Db.InsertOptions;
import com.oliviadb.client.modeltest.InsertManyLiveTest.Account;
import com.oliviadb.client.modeltest.InsertManyLiveTest.Balance;
import com.oliviadb.client.modeltest.InsertManyLiveTest.Customer;
import com.oliviadb.client.modeltest.InsertManyLiveTest.Name;
import com.oliviadb.client.v2.Keys;
import com.oliviadb.client.v2.Listing;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code AsyncV2Db} (spec sdk-dsl.md 7, OliviaDB/oliviadb#354): the names of {@code V2Db} as futures, and what a
 * cancelled future leaves behind.
 */
class AsyncV2DbLiveTest {
    private static final Function<JsonNode, Long> BALANCE =
            n -> n.path("fields").path("balance").asLong();

    private static List<String> signatures(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers()))
                .filter(m -> !java.lang.reflect.Modifier.isStatic(m.getModifiers()) && !m.isSynthetic())
                .map(m -> m.getName() + Arrays.toString(m.getParameterTypes()))
                .collect(Collectors.toList());
    }

    @Test
    void everyMethodOfV2DbIsOnTheAsyncHandle() {
        List<String> missing = new ArrayList<>(signatures(V2Db.class));
        missing.removeAll(signatures(AsyncV2Db.class));
        // The handle's own way to it.
        missing.removeIf(s -> s.startsWith("async["));
        assertEquals(List.of(), missing);
    }

    private static OliviaDbClient client(ModelServer server) {
        var builder = OliviaDbClient.builder(URI.create(server.url)).apiKey(ModelServer.KEY);
        return (server.ca == null ? builder : builder.caFile(server.ca)).build();
    }

    @Test
    void theCallsAnswerAsTheBlockingOnes(@TempDir Path dir) throws Exception {
        try (var server = ModelServer.start(dir, InsertManyLiveTest.SCHEMA);
                var client = client(server)) {
            var db = new AsyncV2Db(new V2Db(client));
            var c = new Customer("H1");
            db.insert(new Name("n"), Keys.of(c)).get(20, TimeUnit.SECONDS);
            db.insert(new Balance(1), Keys.of(c, new Account("a"))).get(20, TimeUnit.SECONDS);
            assertEquals(1L, db.get(BALANCE, c, new Account("a")).get(20, TimeUnit.SECONDS));
            db.transaction(t -> {
                        t.read(BALANCE, c, new Account("a"));
                        t.insert(new Balance(2), Keys.of(c, new Account("b")));
                    })
                    .get(20, TimeUnit.SECONDS);
            Listing<Long, ?, ?> accounts = Listing.nodes("Customer/H1/Account", BALANCE, null, false);
            var all = db.all(accounts);
            List<Long> seen = new ArrayList<>();
            for (var item = all.next().get(20, TimeUnit.SECONDS);
                    item.isPresent();
                    item = all.next().get(20, TimeUnit.SECONDS)) {
                seen.add(item.get());
            }
            assertEquals(List.of(1L, 2L), seen);
        }
    }

    @Test
    void aCancelledFutureSendsNothingFurther(@TempDir Path dir) throws Exception {
        try (var server = ModelServer.start(dir, InsertManyLiveTest.SCHEMA);
                var client = client(server)) {
            var blocking = new V2Db(client);
            var c = new Customer("X1");
            blocking.insert(new Name("n"), Keys.of(c));
            for (boolean load : new boolean[] {false, true}) {
                var done = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var sent = new AtomicInteger();
                var executor = Executors.newSingleThreadExecutor();
                var db = new AsyncV2Db(new V2Db(held(client, done, release, sent)), executor);
                var rows = new ArrayList<V2Db.Row>();
                for (int n = 0; n < 6; n++) {
                    rows.add(new V2Db.Row(new Balance(n), Keys.of(c, new Account("l" + n))));
                }
                var future = load
                        ? db.insertMany(rows, InsertOptions.DEFAULT.withChunk(2))
                        : db.transaction(t -> {
                            t.idempotencyKey("x1");
                            t.insert(new Balance(1), Keys.of(c, new Account("one")));
                        });
                assertTrue(done.await(30, TimeUnit.SECONDS));
                future.cancel(true);
                release.countDown();
                executor.shutdown();
                assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
                assertEquals(1, sent.get(), "load " + load);
            }
            // Committed although cancelled: the key tells.
            assertTrue(blocking.txnResult("x1").isPresent());
        }
    }

    /** The server does each transaction and the answer comes back only after {@code release}. */
    private static JsonTransport held(
            OliviaDbClient server, CountDownLatch done, CountDownLatch release, AtomicInteger sent) {
        return new JsonTransport() {
            @Override
            public JsonNode request(String method, String path, Object body) {
                return hold(path, server.request(method, path, body));
            }

            @Override
            public JsonNode requestKeyed(String method, String path, Object body, String key) {
                return hold(path, server.requestKeyed(method, path, body, key));
            }

            private JsonNode hold(String path, JsonNode answer) {
                if ("/v1/txn".equals(path)) {
                    sent.incrementAndGet();
                    done.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return answer;
            }
        };
    }
}
