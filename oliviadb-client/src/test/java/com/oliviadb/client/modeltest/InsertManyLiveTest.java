// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.V2Db;
import com.oliviadb.client.dsl.V2Db.InsertOptions;
import com.oliviadb.client.dsl.V2Db.PartState;
import com.oliviadb.client.v2.CanInsert;
import com.oliviadb.client.v2.Fields;
import com.oliviadb.client.v2.KeyType;
import com.oliviadb.client.v2.Keys;
import com.oliviadb.client.v2.NodeKey;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code V2Db.insertMany} (spec sdk-dsl.md 3.9) against a server: a repeat under an idempotency key after the
 * connection is lost behind each transaction in turn stores every row once.
 */
class InsertManyLiveTest {
    static final String SCHEMA = """
            schema load version 1

            aggregate Customer {
              key id: string(8)
              1 name: string(40)

              child Account [no: string(8)] unique {
                1 balance: int64
              }
              child Entry [seq: uint64 auto per_parent] unique {
                1 balance: int64
              }
            }

            profile app for service "app" {
              idempotency keep 1h
              get Customer/{id}/**
              insert Customer
              insert Customer/{id}/Account
              insert Customer/{id}/Entry
            }
            """;

    record Customer(String id) implements CanInsert {
        @Override
        public String tpath() {
            return "Customer";
        }

        @Override
        public ObjectNode toWire() {
            return JsonNodeFactory.instance.objectNode().put("id", id);
        }
    }

    record Account(String no) implements CanInsert {
        @Override
        public String tpath() {
            return "Customer/Account";
        }

        @Override
        public ObjectNode toWire() {
            return JsonNodeFactory.instance.objectNode().put("no", no);
        }
    }

    record Entry(long seq) implements CanInsert {
        static final KeyType<Entry> TYPE = new KeyType<>("Customer/Entry", List.of("seq"));

        @Override
        public String tpath() {
            return "Customer/Entry";
        }

        @Override
        public ObjectNode toWire() {
            return JsonNodeFactory.instance.objectNode().put("seq", Long.toString(seq));
        }
    }

    record Balance(long balance) implements Fields {
        @Override
        public ObjectNode toFields() {
            return JsonNodeFactory.instance.objectNode().put("balance", balance);
        }
    }

    record Name(String name) implements Fields {
        @Override
        public ObjectNode toFields() {
            return JsonNodeFactory.instance.objectNode().put("name", name);
        }
    }

    /** Loses the answer of the {@code at}-th transaction, which the server has done, and every request after it. */
    private static JsonTransport cut(OliviaDbClient server, int at) {
        return new JsonTransport() {
            private int seen;

            @Override
            public JsonNode request(String method, String path, Object body) {
                return send(method, path, () -> server.request(method, path, body));
            }

            @Override
            public JsonNode requestKeyed(String method, String path, Object body, String key) {
                return send(method, path, () -> server.requestKeyed(method, path, body, key));
            }

            private JsonNode send(String method, String path, java.util.function.Supplier<JsonNode> request) {
                if (seen >= at) {
                    throw OliviaDbException.of(
                            503, JsonNodeFactory.instance.objectNode().put("detail", "gone"));
                }
                JsonNode answer = request.get();
                if ("/v1/txn".equals(path) && ++seen == at) {
                    throw OliviaDbException.of(
                            504,
                            JsonNodeFactory.instance
                                    .objectNode()
                                    .put("type", "outcome-unknown")
                                    .put("detail", "the answer is lost"));
                }
                return answer;
            }
        };
    }

    private static OliviaDbClient client(ModelServer server) {
        var builder = OliviaDbClient.builder(URI.create(server.url)).apiKey(ModelServer.KEY);
        return (server.ca == null ? builder : builder.caFile(server.ca)).build();
    }

    private static int stored(OliviaDbClient client, String root, String child) {
        return client.request("GET", "/v1/aggregates/Customer/" + root + "?fetch=" + child, null)
                .path("children")
                .path(child)
                .size();
    }

    @Test
    void aRepeatStoresEveryRowOnce(@TempDir Path dir) throws Exception {
        try (var server = ModelServer.start(dir, SCHEMA);
                var client = client(server)) {
            V2Db db = new V2Db(client);
            for (String child : List.of("Account", "Entry")) {
                for (int at = 1; at <= 6; at++) {
                    List<String> ids = new ArrayList<>();
                    for (int r = 0; r < 3; r++) {
                        String id = child.charAt(0) + "" + at + "-" + r;
                        ids.add(id);
                        db.insert(new Name("n"), Keys.of(new Customer(id)));
                    }
                    var lossy = new V2Db(cut(client, at));
                    var first = load(lossy, child, at, ids);
                    assertTrue(
                            states(first).contains(PartState.UNKNOWN),
                            states(first).toString());
                    var again = load(db, child, at, ids);
                    assertTrue(again.stream().allMatch(V2Db.InsertedRows::allInserted), child + " " + at);
                    assertEquals(
                            java.util.Collections.nCopies(at, PartState.REPLAYED),
                            states(again).subList(0, at),
                            child + " " + at);
                    assertFalse(states(again).contains(PartState.REFUSED));
                    for (String id : ids) {
                        assertEquals(5, stored(client, id, child), id);
                    }
                }
            }
        }
    }

    private static List<V2Db.InsertedRows> load(V2Db db, String child, int at, List<String> ids) {
        var options = InsertOptions.DEFAULT.withChunk(3);
        List<Balance> drafts = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            drafts.add(new Balance(n));
        }
        if ("Entry".equals(child)) {
            return ids.stream()
                    .map(id -> db.insertManyAuto(
                            drafts, Entry.TYPE, List.of(new Customer(id)), options.withIdempotencyKey(child + at + id)))
                    .toList();
        }
        List<V2Db.Row> rows = new ArrayList<>();
        for (String id : ids) {
            for (int n = 0; n < 5; n++) {
                rows.add(row(id, "a" + n, n));
            }
        }
        return List.of(db.insertMany(rows, options.withIdempotencyKey(child + at)));
    }

    private static V2Db.Row row(String id, String no, long balance) {
        return new V2Db.Row(new Balance(balance), Keys.of((NodeKey) new Customer(id), new Account(no)));
    }

    private static List<PartState> states(List<V2Db.InsertedRows> answers) {
        return answers.stream()
                .flatMap(a -> a.transactions().stream())
                .map(V2Db.Part::state)
                .toList();
    }

    @Test
    void otherRowsUnderTheKeyAreAConflictAndWithoutAKeyTheRowsAreSplit(@TempDir Path dir) throws Exception {
        try (var server = ModelServer.start(dir, SCHEMA);
                var client = client(server)) {
            V2Db db = new V2Db(client);
            for (String id : List.of("O1", "S1", "S2")) {
                db.insert(new Name("n"), Keys.of(new Customer(id)));
            }
            var rows = List.of(row("O1", "a0", 0), row("O1", "a1", 1), row("O1", "a2", 2), row("O1", "a3", 3));
            var keyed = InsertOptions.DEFAULT.withChunk(2).withIdempotencyKey("other");
            assertTrue(db.insertMany(rows, keyed).allInserted());
            var more = List.of(row("O1", "a0", 9), row("O1", "a1", 1), row("O1", "a2", 2), row("O1", "a3", 3));
            for (var answer : List.of(db.insertMany(more, keyed), db.insertMany(rows, keyed.withChunk(3)))) {
                assertEquals(PartState.REFUSED, answer.transactions().get(0).state());
                assertInstanceOf(
                        OliviaDbException.IdempotencyConflictException.class,
                        answer.transactions().get(0).error());
                assertEquals(0, answer.inserted());
            }
            assertEquals(4, stored(client, "O1", "Account"));
            var two = db.insertMany(List.of(row("S1", "a", 1), row("S2", "a", 1)));
            assertEquals(
                    List.of("0 0 COMMITTED", "1 1 COMMITTED"),
                    two.transactions().stream()
                            .map(p -> p.first() + " " + p.last() + " " + p.state())
                            .toList());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> db.insertMany(rows, keyed.withIdempotencyKey("k".repeat(254))));
        }
    }

    @Test
    void aTransactionTooLargeStopsAKeyedLoadAndSaysHowToGoOn(@TempDir Path dir) throws Exception {
        try (var server = ModelServer.start(dir, SCHEMA, "\"txn_limits\": {\"max_bytes\": 4000},");
                var client = client(server)) {
            V2Db db = new V2Db(client);
            db.insert(new Name("n"), Keys.of(new Customer("B1")));
            List<V2Db.Row> rows = new ArrayList<>();
            for (int n = 0; n < 400; n++) {
                rows.add(row("B1", "a" + n, n));
            }
            var options = InsertOptions.DEFAULT.withChunk(1000);
            var answer = db.insertMany(rows, options.withIdempotencyKey("big"));
            assertEquals(0, answer.inserted());
            assertTrue(answer.advice().contains("0 rows are committed"), answer.advice());
            assertTrue(answer.advice().contains("a chunk under 400"), answer.advice());
            assertTrue(db.insertMany(rows, options).allInserted());
        }
    }
}
