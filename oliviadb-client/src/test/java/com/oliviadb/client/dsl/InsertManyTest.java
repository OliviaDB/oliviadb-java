// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.TypedRequestsTest.Accounts;
import com.oliviadb.client.dsl.TypedRequestsTest.NewAccount;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** OliviaDB/oliviadb#117: {@code insertMany} sends chunks of inserts, one transaction each. */
class InsertManyTest {
    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger live = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** A node that refuses (409) the transaction that holds {@code failOn}. */
    private Db db(String failOn) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(server);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            peak.accumulateAndGet(live.incrementAndGet(), Math::max);
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            live.decrementAndGet();
            boolean fail = failOn != null && body.contains(failOn);
            // op_index: the place of the operation that holds the path (spec native-protocol.md 4.11).
            int at = fail ? body.substring(0, body.indexOf(failOn)).split("\"op\":\"insert\"", -1).length - 2 : 0;
            String answer = fail
                    ? "{\"type\":\"conflict\",\"title\":\"exists\",\"status\":409,\"retryable\":false,"
                            + "\"op_index\":" + at + ",\"reason\":\"exists\"}"
                    : "{\"version\":5,\"results\":[]}";
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(fail ? 409 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .build());
    }

    private static List<NewAccount> items(int n) {
        List<NewAccount> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new NewAccount("A-" + i, i));
        }
        return out;
    }

    private static final Accounts COLL = new Accounts(Path.root("Account"));

    @Test
    void oneTransactionPerChunkAndAnOutcomeForEveryNode() throws Exception {
        Db db = db(null);
        InsertedMany r = db.insertMany(COLL, items(25), 10, 1);
        assertEquals(3, bodies.size());
        assertTrue(bodies.get(0).contains("\"path\":\"Account/A-3\""));
        assertTrue(r.allInserted());
        assertEquals(25, r.inserted());
    }

    /**
     * OliviaDB/oliviadb#1122: the server limits a request body to 1 MiB (413 body-too-large,
     * nothing applied). 20 nodes of 90 KB are 1.8 MB: halved, all are stored.
     */
    @Test
    void aChunkAboveTheRequestSizeLimitIsHalved() throws Exception {
        List<Integer> sent = new CopyOnWriteArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(server);
        server.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int n = body.split("\"op\":\"insert\"", -1).length - 1;
            sent.add(n);
            boolean large = n * 90_000 > 1 << 20;
            String answer = large
                    ? "{\"type\":\"https://olivia-db.com/problems/body-too-large\",\"title\":\"too large\","
                            + "\"status\":413,\"retryable\":false}"
                    : "{\"version\":1,\"results\":[]}";
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(large ? 413 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Db db = new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .build());
        InsertedMany r = db.insertMany(COLL, items(20), 100, 1);
        assertEquals(List.of(20, 10, 10), sent);
        assertEquals(20, r.inserted());
    }

    @Test
    void inOrderTheFirstFailedChunkStopsTheRest() throws Exception {
        Db db = db("\"Account/A-10\"");
        InsertedMany r = db.insertMany(COLL, items(25), 10, 1);
        assertEquals(2, bodies.size());
        assertEquals(10, r.inserted());
        assertNotNull(r.items().get(10).error());
        assertTrue(r.items().get(10).sent());
        assertFalse(r.items().get(20).sent());
    }

    @Test
    void theNodeTheServerNamesIsTheCauseOfAFailedChunk() throws Exception {
        Db db = db("\"Account/A-13\"");
        InsertedMany r = db.insertMany(COLL, items(25), 10, 1);
        assertEquals(List.of(13), r.causes());
        assertTrue(r.items().get(13).cause());
        assertNotNull(r.items().get(12).error());
        assertFalse(r.items().get(12).cause());
    }

    @Test
    void concurrentlyEveryChunkIsAttemptedAndChunksOverlap() throws Exception {
        Db db = db("\"Account/A-10\"");
        InsertedMany r = db.insertMany(COLL, items(40), 10, 4);
        assertEquals(4, bodies.size());
        assertEquals(30, r.inserted());
        assertTrue(peak.get() > 1);
    }

    /** A node that refuses (403) a transaction that writes more than one root, as {@code txn scope aggregate}. */
    private Db scopeAggregate() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.oliviadb.client.TestServers.noCapabilities(server);
        server.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(body);
            var roots = new java.util.HashSet<String>();
            var m = java.util.regex.Pattern.compile("\"path\":\"(Account/[^/\"]+)")
                    .matcher(body);
            while (m.find()) {
                roots.add(m.group(1));
            }
            boolean refuse = roots.size() > 1;
            String answer = refuse
                    ? "{\"type\":\"forbidden\",\"title\":\"scope\",\"status\":403,\"retryable\":false}"
                    : "{\"version\":5,\"results\":[]}";
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(refuse ? 403 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .build());
    }

    @Test
    void aChunkOfSeveralRootsRefusedWith403IsSentAgainPerRoot() throws Exception {
        // Issue 269: under txn scope aggregate a chunk of several roots is refused whole (403).
        Db db = scopeAggregate();
        InsertedMany r = db.insertMany(COLL, items(25), 10, 1);
        assertTrue(r.allInserted(), r.items().get(0).error() + "");
        assertEquals(25, r.inserted());
        // the first chunk once whole (refused), then 25 single-root transactions
        assertEquals(26, bodies.size());
    }

    @Test
    void nothingIsNoRequest() throws Exception {
        Db db = db(null);
        assertTrue(db.insertMany(COLL, List.<NewAccount>of()).items().isEmpty());
        assertEquals(0, bodies.size());
    }
}
