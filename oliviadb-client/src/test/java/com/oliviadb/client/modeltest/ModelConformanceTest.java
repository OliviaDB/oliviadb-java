// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.model.Address;
import com.oliviadb.client.model.ConcurrentUpdateException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Repository;
import com.oliviadb.client.model.Tx;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every case of {@code conformance/model-operations.json} (spec sdk-model.md 12) through the model's classes against a
 * server: the operations of the case, and the requests they must send with the server's answers.
 */
class ModelConformanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    static Path dir;

    private static ModelServer server;
    private static JsonNode data;

    @BeforeAll
    static void start() throws Exception {
        try (var in = ModelConformanceTest.class.getResourceAsStream("/conformance/model-operations.json")) {
            data = JSON.readTree(in);
        }
        server = ModelServer.start(dir, data.get("schema").asText());
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
    }

    @TestFactory
    Stream<DynamicTest> cases() {
        List<DynamicTest> tests = new ArrayList<>();
        data.get("cases")
                .forEach(c -> tests.add(DynamicTest.dynamicTest(c.get("name").asText(), () -> new Case(c).run())));
        assertEquals(15, tests.size());
        return tests.stream();
    }

    /** The model's transport: every request must be the case's next one. */
    private static final class Recording implements JsonTransport {
        private final OliviaDbClient real;
        private final OliviaDbClient other;
        private final List<JsonNode> expected = new ArrayList<>();
        private final Map<String, String> versions = new HashMap<>();
        private final Map<String, String> keys = new HashMap<>();
        private int next;
        boolean dropFirst;
        boolean checking;
        String mismatch;

        Recording(OliviaDbClient real, OliviaDbClient other) {
            this.real = real;
            this.other = other;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            return send(method, path, (JsonNode) body, null);
        }

        @Override
        public JsonNode requestKeyed(String method, String path, Object body, String key) {
            return send(method, path, (JsonNode) body, key);
        }

        private JsonNode send(String method, String path, JsonNode body, String key) {
            if (!checking) {
                return key == null ? real.request(method, path, body) : real.requestKeyed(method, path, body, key);
            }
            others();
            if (next == expected.size()) {
                return mismatch("one request more: " + method + " " + path + " " + body);
            }
            JsonNode want = expected.get(next++);
            String where = "request " + (next - 1) + ": ";
            if (!want.get("method").asText().equals(method)
                    || !want.get("path").asText().equals(path)) {
                return mismatch(where + method + " " + path + " " + body + ", not " + want);
            }
            ObjectNode sent = body == null ? null : ((ObjectNode) body).deepCopy();
            if (sent != null && sent.has("idempotency_key")) {
                String k = sent.remove("idempotency_key").asText();
                if (want.has("key")) {
                    String had = keys.putIfAbsent(want.get("key").asText(), k);
                    if (had != null && !had.equals(k)) {
                        return mismatch(where + "sent again under another key");
                    }
                }
            }
            // The key of a single node's write goes in the header, as it is.
            if (want.has("header_key")) {
                if (key == null) {
                    return mismatch(where + "no Idempotency-Key");
                }
                String had = keys.putIfAbsent(want.get("header_key").asText(), key);
                if (had != null && !had.equals(key)) {
                    return mismatch(where + "Idempotency-Key " + key + " is not " + had);
                }
            }
            JsonNode wanted = want.has("body") ? bind(want.get("body")) : null;
            if (!java.util.Objects.equals(wanted, sent)) {
                return mismatch(where + method + " " + path + " " + sent + ", not " + wanted);
            }
            JsonNode answer;
            int status = want.get("answer").get("status").asInt();
            try {
                answer = key == null ? real.request(method, path, body) : real.requestKeyed(method, path, body, key);
            } catch (OliviaDbException e) {
                if (e.status() != status) {
                    mismatch(where + "status " + e.status() + ", not " + status + ": " + e.problem());
                }
                differs(want.get("answer").get("body"), e.problem(), where);
                throw e;
            }
            differs(want.get("answer").get("body"), answer, where);
            if (dropFirst) {
                dropFirst = false;
                throw OliviaDbException.of(
                        504,
                        JSON.createObjectNode().put("type", "outcome-unknown").put("detail", "the answer is lost"));
            }
            return answer;
        }

        private JsonNode mismatch(String what) {
            mismatch = mismatch == null ? what : mismatch;
            throw new AssertionError(what);
        }

        private void differs(JsonNode want, JsonNode got, String at) {
            if (want.isTextual() && want.asText().matches("V[0-9]+")) {
                String had = versions.putIfAbsent(want.asText(), got.asText());
                if (had != null && !had.equals(got.asText())) {
                    mismatch(at + " " + got + " is not " + want.asText());
                }
            } else if (want.isObject()) {
                want.fieldNames().forEachRemaining(name -> {
                    if (!got.has(name)) {
                        mismatch(at + "." + name + " is absent in " + got);
                    }
                    differs(want.get(name), got.get(name), at + "." + name);
                });
            } else if (want.isArray() && got.isArray() && want.size() == got.size()) {
                for (int i = 0; i < want.size(); i++) {
                    differs(want.get(i), got.get(i), at + "[" + i + "]");
                }
            } else if (!want.equals(got)) {
                mismatch(at + " " + got + ", not " + want);
            }
        }

        private JsonNode bind(JsonNode v) {
            if (v.isTextual()) {
                String bound = versions.get(v.asText());
                return bound == null ? v : JSON.getNodeFactory().textNode(bound);
            }
            if (v.isObject()) {
                ObjectNode o = JSON.createObjectNode();
                v.fields().forEachRemaining(e -> o.set(e.getKey(), bind(e.getValue())));
                return o;
            }
            if (v.isArray()) {
                var a = JSON.createArrayNode();
                v.forEach(x -> a.add(bind(x)));
                return a;
            }
            return v;
        }

        /** Sends the requests of others that stand before the model's next one. */
        void others() {
            while (next < expected.size() && expected.get(next).path("other").asBoolean()) {
                JsonNode want = expected.get(next++);
                OliviaDbClient who = "read".equals(want.path("key_scopes").asText()) ? other : real;
                int status = want.get("answer").get("status").asInt();
                try {
                    String method = want.get("method").asText();
                    String path = want.get("path").asText();
                    JsonNode body = bind(want.get("body"));
                    JsonNode answer = want.has("header_key")
                            ? who.requestKeyed(
                                    method,
                                    path,
                                    body,
                                    keys.get(want.get("header_key").asText()))
                            : who.request(method, path, body);
                    differs(want.get("answer").get("body"), answer, "another's request: ");
                    if (status >= 300) {
                        mismatch("another's request " + want + " was answered");
                    }
                } catch (OliviaDbException e) {
                    assertEquals(status, e.status(), e.getMessage());
                }
            }
        }
    }

    private final class Case {
        private final JsonNode c;
        private final Map<String, Object> objects = new HashMap<>();
        private Recording transport;
        private EntityDb db;

        Case(JsonNode c) {
            this.c = c;
        }

        void run() throws Exception {
            OliviaDbClient writer = server.client(ModelServer.KEY);
            OliviaDbClient reader = server.client(ModelServer.READ_KEY);
            for (String id : List.of("C1", "C2", "C3")) {
                try {
                    writer.request("DELETE", "/v1/aggregates/Customer/" + id, null);
                } catch (OliviaDbException.NotFoundException absent) {
                    // nothing to delete
                }
            }
            for (JsonNode seed : data.get("seed")) {
                writer.request(seed.get("method").asText(), seed.get("path").asText(), seed.get("body"));
            }
            boolean readOnly =
                    c.get("requests").get(0).path("key_scopes").asText().equals("read");
            transport = new Recording(readOnly ? reader : writer, reader);
            db = EntityDb.open(transport, "shop", 1, Customer.class, Order.class);
            c.get("requests").forEach(transport.expected::add);
            transport.checking = true;
            for (JsonNode step : c.get("steps")) {
                step(step);
            }
            transport.others();
            if (transport.mismatch != null) {
                fail(transport.mismatch);
            }
            assertEquals(transport.expected.size(), transport.next, "requests not sent");
        }

        private void step(JsonNode s) throws Exception {
            String raises = s.path("raises").asText(null);
            try {
                perform(s);
            } catch (ConcurrentUpdateException e) {
                assertEquals("ConcurrentUpdate", raises, e.toString());
                return;
            } catch (Customer.Duplicate e) {
                assertEquals("DuplicateCustomer", raises);
                assertInstanceOf(OliviaDbException.DuplicateKeyException.class, e.getCause());
                return;
            }
            if (raises != null) {
                fail(s + " did not raise; " + transport.mismatch);
            }
        }

        private void perform(JsonNode s) throws Exception {
            Repository<Customer> customers = db.repository(Customer.class);
            switch (s.get("do").asText()) {
                case "get" ->
                    objects.put(
                            s.get("as").asText(),
                            customers.get(
                                    db.ref(Customer.class, s.get("key").get(0).asText())));
                case "set" -> set((Customer) objects.get(s.get("on").asText()), s);
                case "copy" -> {
                    Customer from = (Customer) objects.get(s.get("from").asText());
                    Customer to = new Customer(from.id, from.name, from.email, from.balance.toPlainString());
                    set(to, s);
                    objects.put(s.get("as").asText(), to);
                }
                case "save" -> db.save((Customer) objects.get(s.get("on").asText()));
                case "save_by_field" ->
                    db.saveByField((Customer) objects.get(s.get("on").asText()));
                case "update" ->
                    db.update((Customer) objects.get(s.get("before").asText()), (Customer)
                            objects.get(s.get("after").asText()));
                case "insert" -> {
                    JsonNode v = s.get("value");
                    db.insert(new Customer(
                            v.get("id").asText(),
                            v.get("name").asText(),
                            v.get("email").asText(),
                            v.get("balance").asText()));
                }
                case "run_txn" -> {
                    transport.dropFirst = s.path("drop_first_answer").asBoolean();
                    int attempts = s.path("max_attempts").asInt(4);
                    if (attempts == 4) {
                        db.runTxn(tx -> {
                            s.get("steps").forEach(in -> inside(tx, in));
                        });
                    } else {
                        db.transaction(tx -> {
                            s.get("steps").forEach(in -> inside(tx, in));
                        });
                    }
                }
                case "txn_result" ->
                    // The result of the key the SDK sent: it is found only if the header held the key as it is.
                    assertTrue(db.txnResult(transport.keys.get(s.get("key").asText()))
                            .isPresent());
                default -> fail("a step this test does not know: " + s);
            }
        }

        private void set(Customer c, JsonNode s) {
            assertEquals("name", s.get("field").asText());
            c.name = s.get("value").asText();
        }

        private Address<Customer> ref(Tx tx, JsonNode ref) {
            assertEquals("Customer", ref.get(0).asText());
            return tx.ref(Customer.class, ref.get(1).asText());
        }

        private void inside(Tx tx, JsonNode s) {
            switch (s.get("do").asText()) {
                case "get" -> {
                    Address<Customer> a = s.has("ref")
                            ? ref(tx, s.get("ref"))
                            : tx.ref(Customer.class, s.get("key").get(0).asText());
                    objects.put(s.get("as").asText(), s.has("fetch") ? tx.get(a, Customer_.ORDERS) : tx.get(a));
                }
                case "find" -> {
                    String key = s.get("key").get(0).asText();
                    if (s.has("ref")) {
                        assertEquals(
                                java.util.Optional.empty(),
                                tx.find(ref(tx, s.get("ref")).child(Order.class, key)));
                    } else {
                        assertEquals(java.util.Optional.empty(), tx.find(tx.ref(Customer.class, key)));
                    }
                }
                case "set" -> set((Customer) objects.get(s.get("on").asText()), s);
                case "save" -> tx.save((Customer) objects.get(s.get("on").asText()));
                case "check" ->
                    tx.check(
                            ref(tx, s.get("ref")),
                            Customer_.BALANCE.ge(new BigDecimal(
                                    s.get("where").get("balance").get("ge").asText())));
                case "increment" ->
                    tx.increment(
                            ref(tx, s.get("ref")),
                            Customer_.BALANCE,
                            new BigDecimal(s.get("by").asText()));
                case "insert_under" -> {
                    JsonNode v = s.get("value");
                    tx.insertUnder(
                            ref(tx, s.get("ref")),
                            new Order(
                                    v.get("number").asText(),
                                    v.get("item").asText(),
                                    new BigDecimal(v.get("total").asText())));
                }
                default -> fail("a step this test does not know: " + s);
            }
        }
    }
}
