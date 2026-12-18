// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#359 java 6 (a filter of another type is refused before the request) and
 * #353 (one continuation value, {@code from} and {@code order=desc} on a listing). Expected
 * request members: native-protocol.md 4.6 ({@code where}, {@code from}, {@code order=desc},
 * {@code after} is the {@code next} of an earlier answer).
 */
class ListRequestShapeTest {
    private HttpServer server;
    private final List<String> queries = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    static class AccountWhere extends Where {
        AccountWhere nextSeq(Order cmp, long v) {
            compare("next_seq", cmp, v);
            return this;
        }
    }

    static class OtherWhere extends Where {
        OtherWhere nextSeq(Order cmp, long v) {
            compare("next_seq", cmp, v);
            return this;
        }
    }

    record Filtered(Path path) implements CollPath<RowTest.Account, Void>, CanFilter<AccountWhere> {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }

        @Override
        public AccountWhere where() {
            return new AccountWhere();
        }
    }

    private HttpDb db() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            queries.add(x.getRequestURI().toString());
            byte[] b = ("{\"nodes\":[{\"type\":\"Account\",\"layout\":\"sha256:a\",\"key\":{\"number\":\"1\"},"
                            + "\"fields\":{\"next_seq\":6}}],\"version\":7,\"next\":\"tok/en\"}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    @Test
    void aFilterOfAnotherTypeIsRefusedBeforeTheRequest() throws Exception {
        HttpDb db = db();
        var coll = new Filtered(Path.root("Account"));
        var e = assertThrows(
                IllegalArgumentException.class, () -> db.list(coll).where(new OtherWhere().nextSeq(Where.Order.GT, 1)));
        assertTrue(e.getMessage().contains("OtherWhere"), e.getMessage());
        assertTrue(queries.isEmpty());
        db.list(coll).where(new AccountWhere().nextSeq(Where.Order.GT, 1)).send();
        assertTrue(queries.get(0).contains("where="), queries.get(0));
    }

    @Test
    void aCursorIsTheNextOfThePageAndGoesBackAsAfter() throws Exception {
        HttpDb db = db();
        var coll = new TypedRequestsTest.Unlimited(Path.root("Account"));
        Page<RowTest.Account> first = db.list(coll).limit(1).send();
        Cursor c = first.cursor().orElseThrow();
        assertEquals("tok/en", c.text());
        db.list(coll).after(c).limit(1).send();
        assertTrue(queries.get(1).contains("after=tok%2Fen"), queries.get(1));
    }

    @Test
    void fromAndDescendingAreListingMembers() throws Exception {
        HttpDb db = db();
        var coll = new TypedRequestsTest.Unlimited(Path.root("Account"));
        db.list(coll).from("A1").descending().limit(20).send();
        String q = queries.get(0);
        assertTrue(q.contains("order=desc") && q.contains("from=A1") && q.contains("limit=20"), q);
    }
}
