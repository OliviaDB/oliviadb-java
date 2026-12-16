// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#252 and #266: a listing of more than one page, and its count, on a profile
 * without {@code as_of allowed}. The server answers 403 for the {@code as_of} that a continuation
 * pins to the first page's version; the walk goes on without it. The answers are those of the
 * network API (core {@code docs/network-api.md}, "Problem documents").
 */
class PlainProfilePagingTest {
    private HttpServer server;
    private final List<String> queries = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static String node(String number) {
        return "{\"type\":\"Account\",\"layout\":\"sha256:a\",\"key\":{\"number\":\"" + number
                + "\"},\"fields\":{\"next_seq\":6}}";
    }

    /** Three pages by cursor; a request with {@code as_of} is refused unless {@code allowed}. */
    private HttpDb db(boolean allowed) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            String q = x.getRequestURI().toString();
            queries.add(q);
            boolean count = q.contains("count=true");
            int page = q.contains("after=c") ? 2 : q.contains("after=a") ? 1 : 0;
            String next = new String[] {"\"a\"", "\"c\"", "null"}[page];
            String number = new String[] {"1", "2", "3"}[page];
            String body;
            int status = 200;
            if (q.contains("as_of=") && !allowed) {
                status = 403;
                body = "{\"type\":\"forbidden\",\"status\":403,\"detail\":\"profile app does not allow reads as of a"
                        + " time (consistency strong, as_of allowed)\",\"retryable\":false}";
            } else if (count) {
                body = "{\"count\":1,\"version\":" + (7 + 2 * page) + ",\"next\":" + next + "}";
            } else {
                body = "{\"nodes\":[" + node(number) + "],\"version\":" + (7 + 2 * page) + ",\"next\":" + next + "}";
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    private static TypedRequestsTest.Unlimited coll() {
        return new TypedRequestsTest.Unlimited(Path.root("Account"));
    }

    private static List<String> afterAndAsOf(List<String> queries) {
        List<String> out = new ArrayList<>();
        for (String q : queries) {
            out.add(param(q, "after") + "/" + param(q, "as_of"));
        }
        return out;
    }

    private static String param(String q, String name) {
        int i = q.indexOf(name + "=");
        if (i < 0) {
            return "-";
        }
        int end = q.indexOf('&', i);
        return q.substring(i + name.length() + 1, end < 0 ? q.length() : end);
    }

    @Test
    void allGoesOnWithoutAsOfAfterTheFirst403() throws Exception {
        HttpDb db = db(false);
        int n = 0;
        for (var a : db.list(coll()).all()) {
            assertNotNull(a);
            n++;
        }
        assertEquals(3, n);
        assertEquals(List.of("-/-", "a/7", "a/-", "c/-"), afterAndAsOf(queries));
    }

    @Test
    void countGoesOnWithoutAsOfAfterTheFirst403() throws Exception {
        assertEquals(3, db(false).list(coll()).count());
        assertEquals(List.of("-/-", "a/7", "a/-", "c/-"), afterAndAsOf(queries));
    }

    @Test
    void aProfileThatAllowsAsOfKeepsTheSnapshot() throws Exception {
        HttpDb db = db(true);
        for (var a : db.list(coll()).all()) {
            assertNotNull(a);
        }
        assertEquals(List.of("-/-", "a/7", "c/7"), afterAndAsOf(queries));
    }

    @Test
    void anAsOfTheCallerGaveIsNotDropped() throws Exception {
        HttpDb db = db(false);
        var all = db.list(coll()).asOf(5).all();
        var e = assertThrows(com.oliviadb.client.OliviaDbException.class, () -> all.forEach(a -> {}));
        assertTrue(e.refusesAsOf());
    }
}
