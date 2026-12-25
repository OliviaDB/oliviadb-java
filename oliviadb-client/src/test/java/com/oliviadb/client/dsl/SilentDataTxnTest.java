// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#343, #347, #348, #351, #352. Expected values follow from the contracts: a
 * transaction whose answer has {@code results_omitted} is committed (native-protocol.md 4) and must
 * not be sent again; a path is {@code Type/key/Type/key} (path-keys.md); {@code POST /v1/txn} is
 * sent once per run of the function.
 */
class SilentDataTxnTest {
    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> lastPath = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private Db db(int status, String answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(server);
        server.createContext("/", x -> {
            requests.incrementAndGet();
            lastPath.set(x.getRequestURI().toString());
            x.getRequestBody().readAllBytes();
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new Db(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    @Test
    void aCommittedTransactionWithBoundValuesReturnsAndTheValueSaysItIsUnknown() throws Exception {
        Db db = db(200, "{\"version\":21,\"results\":[],\"results_omitted\":true}");
        Written.Done<Bound<Long>> done = db.txnValue(t -> t.updateAs(
                new TxnBindingsTest.AccountPath(Path.root("Account").level("A1")),
                p -> p.addNextSeq(1),
                TxnBindingsTest.NEXT_SEQ));
        assertEquals(1, requests.get(), "a committed write is not sent again");
        assertTrue(done.written().resultsOmitted());
        assertEquals(21, done.written().version());
        OliviaDbException e = assertThrows(
                OliviaDbException.OutcomeUnknownException.class,
                () -> done.value().value());
        assertFalse(e.retryable());
        assertEquals(
                21, ((OliviaDbException.OutcomeUnknownException) e).version().getAsLong());
    }

    @Test
    void aWriteCannotAddressATwinByPositionAndATypedPathMustNameItsType() throws Exception {
        Db db = db(200, "{\"version\":3,\"results\":[]}");
        var byPosition = new TypedRequestsTest.AccountPath(Path.root("Account").level("A1@0"));
        assertThrows(IllegalArgumentException.class, () -> db.delete(byPosition));
        assertThrows(IllegalArgumentException.class, () -> db.txn(t -> t.delete(byPosition)));
        // A path of another type or level, as a request body can carry.
        var other = new TypedRequestsTest.AccountPath(Path.of("Posting/ACC-9,1"));
        assertThrows(IllegalArgumentException.class, () -> db.delete(other));
        assertEquals(0, requests.get(), "nothing was sent");
        db.delete(new TypedRequestsTest.AccountPath(Path.root("Account").level("A1~0001")));
        assertEquals(1, requests.get());
    }

    @Test
    void anAsyncTransactionRunsOnTheExecutorGivenAndNeverOnTheCommonPool() throws Exception {
        Db db = db(200, "{\"version\":3,\"results\":[]}");
        AtomicReference<String> where = new AtomicReference<>();
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "mine"));
        try {
            db.txnValueAsync(
                            t -> {
                                where.set(Thread.currentThread().getName());
                                return 1;
                            },
                            0,
                            pool)
                    .get(10, TimeUnit.SECONDS);
            assertEquals("mine", where.get());
            db.txnValueAsync(t -> {
                        where.set(Thread.currentThread().getName());
                        return 1;
                    })
                    .get(10, TimeUnit.SECONDS);
            assertFalse(where.get().startsWith("ForkJoinPool"), where.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theRunOfTheFunctionIsNumberedFromOne() throws Exception {
        // The first run is number 1. This one did not read the version it states, so there is no second
        // run (OliviaDB/oliviadb#351; TxnReadTest has the numbers of the runs after a refused read).
        Db db = db(
                412,
                "{\"type\":\"https://olivia-db.com/problems/precondition-failed\",\"title\":\"precondition failed\",\"status\":412}");
        var seen = new java.util.ArrayList<Integer>();
        assertThrows(
                OliviaDbException.PreconditionFailedException.class,
                () -> db.txnValue(
                        t -> {
                            seen.add(t.attempt());
                            t.unchangedSince(
                                    new TypedRequestsTest.AccountPath(
                                            Path.root("Account").level("A1")),
                                    t.attempt());
                            return null;
                        },
                        1));
        assertEquals(java.util.List.of(1), seen);
        assertEquals(1, requests.get());
    }
}
