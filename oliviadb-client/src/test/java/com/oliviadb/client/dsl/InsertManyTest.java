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
            String answer = fail
                    ? "{\"type\":\"conflict\",\"title\":\"exists\",\"status\":409,\"retryable\":false}"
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
    void concurrentlyEveryChunkIsAttemptedAndChunksOverlap() throws Exception {
        Db db = db("\"Account/A-10\"");
        InsertedMany r = db.insertMany(COLL, items(40), 10, 4);
        assertEquals(4, bodies.size());
        assertEquals(30, r.inserted());
        assertTrue(peak.get() > 1);
    }

    @Test
    void nothingIsNoRequest() throws Exception {
        Db db = db(null);
        assertTrue(db.insertMany(COLL, List.<NewAccount>of()).items().isEmpty());
        assertEquals(0, bodies.size());
    }
}
