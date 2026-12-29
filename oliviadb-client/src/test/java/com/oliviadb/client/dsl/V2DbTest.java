// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.model.Outcome;
import com.oliviadb.client.v2.CanDelete;
import com.oliviadb.client.v2.CanInsert;
import com.oliviadb.client.v2.CanPut;
import com.oliviadb.client.v2.CanUpdate;
import com.oliviadb.client.v2.Codecs;
import com.oliviadb.client.v2.Condition;
import com.oliviadb.client.v2.Fields;
import com.oliviadb.client.v2.Guards;
import com.oliviadb.client.v2.KeyType;
import com.oliviadb.client.v2.Keys;
import com.oliviadb.client.v2.NodeKey;
import com.oliviadb.client.v2.Version;
import com.oliviadb.client.v2.WireException;
import com.oliviadb.client.v2.Written;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#565: the version 2 handle sends keys, drafts and patches. Request shapes are those of spec
 * {@code native-protocol.md} 4.11. The records have the shape of what {@code oliviadb codegen --api 2 --lang java}
 * writes.
 */
class V2DbTest {
    static final ObjectMapper JSON = new ObjectMapper();

    record CustomerKey(String id) implements CanUpdate, CanDelete {
        @Override
        public String tpath() {
            return "Customer";
        }

        @Override
        public ObjectNode toWire() {
            var m = JsonNodeFactory.instance.objectNode();
            m.set("id", Codecs.STRING.encode(id));
            return m;
        }
    }

    record AccountKey(String number) implements CanInsert, CanPut, CanUpdate, CanDelete {
        static final KeyType<AccountKey> TYPE = new KeyType<>("Customer/Account", List.of("number"));

        @Override
        public String tpath() {
            return "Customer/Account";
        }

        @Override
        public ObjectNode toWire() {
            var m = JsonNodeFactory.instance.objectNode();
            m.set("number", Codecs.STRING.encode(number));
            return m;
        }
    }

    record Account(String number, BigDecimal balance) {
        static Account fromWire(JsonNode node) {
            return new Account(
                    node.get("key").get("number").textValue(),
                    Codecs.required(node.get("fields"), "balance", Codecs.DECIMAL));
        }
    }

    record AccountDraft(BigDecimal balance) implements Fields {
        @Override
        public ObjectNode toFields() {
            var m = JsonNodeFactory.instance.objectNode();
            m.set("balance", Codecs.DECIMAL.encode(balance));
            return m;
        }
    }

    static final class Fake implements JsonTransport {
        final List<String> requests = new ArrayList<>();
        final List<JsonNode> bodies = new ArrayList<>();
        final JsonNode answer;

        Fake(String answer) throws Exception {
            this.answer = JSON.readTree(answer);
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            requests.add(method + " " + path);
            bodies.add((JsonNode) body);
            return answer;
        }
    }

    /** {@code sdk-dsl.md} 3.10: one set of names in a write's result and in a change record. */
    @Test
    void theWordsOfTheServerBecomeTheOutcomesOfTheTable() throws Exception {
        var words = List.of(
                "insert", "update", "delete", "unchanged", "check", "read", "move", "copy", "frobnicate", "replace");
        var json = new ObjectMapper().createObjectNode().put("version", "7");
        var results = json.putArray("results");
        words.forEach(w -> results.addObject().put("op", w));
        assertEquals(
                List.of(
                        Outcome.INSERTED,
                        Outcome.UPDATED,
                        Outcome.DELETED,
                        Outcome.CHECKED,
                        Outcome.CHECKED,
                        Outcome.READ,
                        Outcome.MOVED,
                        Outcome.COPIED,
                        new Outcome.Other("frobnicate"),
                        Outcome.UPDATED),
                Written.fromWire(json).results().stream()
                        .map(Written.Result::outcome)
                        .toList());
        assertEquals(Outcome.UPDATED, new Change<Object>("k", "p", "", "T", "replace", 1, null, null).outcome());
    }

    @Test
    void aNodeIsNamedByTheKeysOfItsLevels() {
        assertEquals(
                "Customer/C%201/Account/A%2C1", NodeKey.path(List.of(new CustomerKey("C 1"), new AccountKey("A,1"))));
        assertThrows(WireException.class, () -> NodeKey.path(List.of()));
    }

    /** OliviaDB/oliviadb#107: an operation added to a kept {@code Txn} would reach nobody, so it throws. */
    @Test
    void aTxnKeptAfterItsRunTakesNoMore() throws Exception {
        var f = new Fake("{\"version\":\"7\",\"results\":[{\"op\":\"delete\"}]}");
        var db = new V2Db(f);
        var keys = Keys.of(new CustomerKey("C1"));
        var kept = new ArrayList<com.oliviadb.client.v2.Txn>();
        java.util.function.Consumer<com.oliviadb.client.v2.Txn> build = t -> {
            kept.add(t);
            t.delete(keys, Guards.none());
        };
        db.runTxn(build);
        db.transaction(build);
        var own = new com.oliviadb.client.v2.Txn();
        own.delete(keys, Guards.none());
        db.send(own);
        kept.add(own);
        assertThrows(
                IllegalArgumentException.class,
                () -> db.runTxn(t -> {
                    kept.add(t);
                    throw new IllegalArgumentException("no");
                }));
        for (var t : kept) {
            var e = assertThrows(IllegalStateException.class, () -> t.delete(keys, Guards.none()));
            assertEquals(
                    "the transaction was already sent: an operation added now would never reach the server",
                    e.getMessage());
        }
        assertEquals(3, f.requests.size());
    }

    @Test
    void anInsertIsOneOperationWithTheDraftFieldsAndTheKey() throws Exception {
        var f = new Fake("{\"version\":\"7\",\"results\":[{\"op\":\"insert\",\"path\":\"Customer/C1/Account/A1\"}]}");
        Written w = new V2Db(f).transaction(t -> {
            t.insert(new AccountDraft(new BigDecimal("5.00")), Keys.of(new CustomerKey("C1"), new AccountKey("A1")));
            t.idempotencyKey("open:A1");
        });
        assertEquals("POST /v1/txn", f.requests.get(0));
        assertEquals(
                JSON.readTree("{\"ops\":[{\"op\":\"insert\",\"path\":\"Customer/C1/Account/A1\","
                        + "\"fields\":{\"balance\":\"5.00\"}}],\"idempotency_key\":\"open:A1\"}"),
                f.bodies.get(0));
        assertEquals("Customer/C1/Account/A1", w.results().get(0).path());
    }

    @Test
    void anAutoKeyInsertGoesToPlusAndItsKeyIsReadFromTheAnswersPath() throws Exception {
        var f = new Fake("{\"version\":\"9\",\"results\":[{\"op\":\"insert\","
                + "\"path\":\"Customer/C1/Account/A%2C7\",\"values\":{\"balance\":\"5.00\"}}]}");
        var r = new V2Db(f)
                .insertAuto(
                        new AccountDraft(new BigDecimal("5.00")),
                        AccountKey.TYPE,
                        List.of(new CustomerKey("C1")),
                        Account::fromWire);
        JsonNode op = f.bodies.get(0).get("ops").get(0);
        assertEquals("insert", op.get("op").textValue());
        assertEquals("Customer/C1/Account/+", op.get("path").textValue());
        assertEquals(true, op.get("returning").booleanValue());
        assertEquals("A,7", r.value().number());
    }

    @Test
    void aPutIsOnePutOperationWithGuardsAndATypedRead() throws Exception {
        var f = new Fake("{\"version\":\"9\",\"results\":[{\"op\":\"update\","
                + "\"path\":\"Customer/C1/Account/A1\",\"values\":{\"balance\":\"1\"}}]}");
        var r = new V2Db(f)
                .put(
                        new AccountDraft(new BigDecimal("1")),
                        Keys.of(new CustomerKey("C1"), new AccountKey("A1")),
                        Guards.none().ifVersion(Version.parse("7")),
                        Account::fromWire);
        JsonNode op = f.bodies.get(0).get("ops").get(0);
        assertEquals("put", op.get("op").textValue());
        assertEquals("Customer/C1/Account/A1", op.get("path").textValue());
        assertEquals("7", op.get("if_version").textValue());
        assertEquals("update", r.written().results().get(0).op());
        assertEquals("A1", r.value().number());
    }

    @Test
    void anUpdateStatesConditionsAndGivesTheTypedReadBack() throws Exception {
        var f = new Fake("{\"version\":\"8\",\"replayed\":false,"
                + "\"results\":[{\"op\":\"update\",\"values\":{\"balance\":\"9.50\"}}]}");
        var cond = JsonNodeFactory.instance.objectNode();
        cond.putObject("balance").put("ge", "0");
        var r = new V2Db(f)
                .update(
                        new AccountDraft(new BigDecimal("9.50")),
                        Keys.of(new CustomerKey("C1"), new AccountKey("A1")),
                        Guards.none()
                                .where(new Condition("funded", cond))
                                .ifVersion(Version.parse("7"))
                                .aggregate(),
                        Account::fromWire);
        JsonNode op = f.bodies.get(0).get("ops").get(0);
        assertEquals("Customer/C1/Account/A1", op.get("path").textValue());
        assertEquals("funded", op.get("where").get(0).get("name").textValue());
        assertEquals("7", op.get("if_version").textValue());
        assertEquals("aggregate", op.get("scope").textValue());
        assertEquals(true, op.get("returning").booleanValue());
        assertEquals(new BigDecimal("9.50"), r.value().balance());
        assertEquals(Boolean.FALSE, r.written().replayed());
    }

    @Test
    void whatCannotWorkIsRefusedBeforeSending() throws Exception {
        var f = new Fake("{}");
        var db = new V2Db(f);
        assertThrows(WireException.class, () -> db.transaction(t -> {}));
        assertThrows(
                WireException.class,
                () -> db.delete(Keys.of(new CustomerKey("C1")), Guards.none().returning()));
        assertThrows(
                WireException.class,
                () -> db.delete(Keys.of(new CustomerKey("C1")), Guards.none().aggregate()));
        assertThrows(WireException.class, () -> new com.oliviadb.client.v2.Txn().idempotencyKey(""));
        assertFalse(!f.requests.isEmpty());
    }

    record AccountAdd(java.util.Optional<BigDecimal> addBalance) implements Fields {
        @Override
        public ObjectNode toFields() {
            return JsonNodeFactory.instance.objectNode();
        }

        @Override
        public ObjectNode toAdd() {
            var m = JsonNodeFactory.instance.objectNode();
            addBalance.ifPresent(x -> m.set("balance", Codecs.DECIMAL.encode(x)));
            return m;
        }
    }

    @Test
    void anAddIsSentAsAddAndAloneItIsEnough() throws Exception {
        var f = new Fake("{\"version\":\"4\",\"results\":[{\"op\":\"update\",\"values\":{\"balance\":\"7.50\"}}]}");
        var db = new V2Db(f);
        var r = db.update(
                new AccountAdd(java.util.Optional.of(new BigDecimal("-2.50"))),
                Keys.of(new CustomerKey("C1"), new AccountKey("A1")),
                Guards.none(),
                Account::fromWire);
        JsonNode op = f.bodies.get(0).get("ops").get(0);
        assertEquals("-2.50", op.get("add").get("balance").textValue());
        assertFalse(op.has("fields"));
        assertEquals(new BigDecimal("7.50"), r.value().balance());
        assertThrows(
                WireException.class,
                () -> db.update(
                        new AccountAdd(java.util.Optional.empty()), Keys.of(new CustomerKey("C1")), Guards.none()));
    }

    record AccountCond(com.oliviadb.client.v2.Cmp<BigDecimal> balance) implements com.oliviadb.client.v2.Cond {
        @Override
        public ObjectNode toCond() {
            var m = JsonNodeFactory.instance.objectNode();
            if (balance != null) {
                m.set("balance", balance.encode(Codecs.DECIMAL));
            }
            return m;
        }
    }

    @Test
    void aTypedConditionIsAComparisonAndAnEmptyOneIsRefused() throws Exception {
        var cmp = new com.oliviadb.client.v2.Cmp<>(null, null, null, new BigDecimal("0"), new BigDecimal("10.5"), null);
        var c = Condition.of("in-range", new AccountCond(cmp));
        assertEquals("in-range", c.name());
        assertEquals(JSON.readTree("{\"balance\":{\"ge\":\"0\",\"lt\":\"10.5\"}}"), c.cond());
        assertThrows(WireException.class, () -> Condition.of(null, new AccountCond(null)));
        assertThrows(
                WireException.class,
                () -> Condition.of(
                        null, new AccountCond(new com.oliviadb.client.v2.Cmp<>(null, null, null, null, null, null))));
    }

    @Test
    void aDeleteTakesConditions() throws Exception {
        var f = new Fake("{\"version\":\"3\",\"results\":[{\"op\":\"delete\"}]}");
        new V2Db(f)
                .delete(
                        Keys.of(new CustomerKey("C1")),
                        Guards.none().ifVersion(Version.parse("2")).ifExists());
        assertEquals(
                JSON.readTree("{\"ops\":[{\"op\":\"delete\",\"path\":\"Customer/C1\",\"if_version\":\"2\","
                        + "\"if_exists\":true}]}"),
                f.bodies.get(0));
    }

    /**
     * RFC 3339 5.6 (hour 00-23, a full date and time with an offset): what is no such time is refused, not rolled over
     * (OliviaDB/oliviadb#341). Every SDK refuses the same texts.
     */
    @Test
    void impossibleAndIncompleteTimesAreRefused() {
        for (String text : new String[] {
            "2026-12-16T24:00:00Z",
            "2026-02-31T10:00:00Z",
            "2026-12-16T10:00:00",
            "2026-12-16 10:00:00Z",
            "2026-12-16T10:00Z",
            "20261216T100000Z",
            "2026-12-16T10:00:00+24:00"
        }) {
            assertThrows(
                    WireException.class, () -> Codecs.TIMESTAMP.decode(JsonNodeFactory.instance.textNode(text)), text);
        }
        assertEquals(
                java.time.Instant.parse("2026-12-16T08:00:00.123456Z"),
                Codecs.TIMESTAMP.decode(JsonNodeFactory.instance.textNode("2026-12-16t10:00:00.1234567+02:00")));
    }

    /** Answers 504 {@code outcome-unknown} a number of times before the stored result. */
    static final class Unknown implements JsonTransport {
        int sent;
        final int failures;

        Unknown(int failures) {
            this.failures = failures;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            sent++;
            try {
                if (sent <= failures) {
                    throw com.oliviadb.client.OliviaDbException.of(
                            504, JSON.readTree("{\"type\":\"outcome-unknown\",\"retryable\":false}"));
                }
                return JSON.readTree("{\"version\":\"8\",\"replayed\":true,\"results\":[{\"op\":\"delete\"}]}");
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * {@code network-api.md}, {@code POST /v1/txn}: a repeat under the key answers the stored result, so a keyed
     * transaction of unknown outcome is sent again, three times at most; one without a key never is.
     */
    @Test
    void a504IsSentAgainUnderTheKeyOnlyAndNotForEver() {
        var two = new Unknown(2);
        var w = new V2Db(two).transaction(t -> {
            t.delete(Keys.of(new CustomerKey("C1")), Guards.none());
            t.idempotencyKey("pay-1");
        });
        assertEquals(3, two.sent);
        assertEquals(Boolean.TRUE, w.replayed());

        var unkeyed = new Unknown(1);
        assertThrows(
                com.oliviadb.client.OliviaDbException.OutcomeUnknownException.class,
                () -> new V2Db(unkeyed).delete(Keys.of(new CustomerKey("C1")), Guards.none()));
        assertEquals(1, unkeyed.sent);

        var forever = new Unknown(99);
        assertThrows(
                com.oliviadb.client.OliviaDbException.OutcomeUnknownException.class,
                () -> new V2Db(forever).transaction(t -> {
                    t.delete(Keys.of(new CustomerKey("C1")), Guards.none());
                    t.idempotencyKey("pay-2");
                }));
        assertEquals(4, forever.sent);
    }

    /**
     * OliviaDB/oliviadb#1230: once a keyed transaction got 504 {@code outcome-unknown} or no answer and later
     * resends get 503, giving up stays {@code OutcomeUnknownException} with the last refusal in its text (sync and
     * async).
     */
    @Test
    void aKeyedTxnUnknownThen503KeepsOutcomeUnknownAndNamesRefusal() throws Exception {
        String refused = "standby behind: durable writes blocked";
        for (boolean dropFirst : new boolean[] {false, true}) {
            JsonTransport transport = new JsonTransport() {
                int sent;

                @Override
                public JsonNode request(String method, String path, Object body) {
                    sent++;
                    try {
                        if (sent == 1) {
                            String detail = dropFirst
                                    ? "connection reset"
                                    : "committed on this node, not confirmed by the standby";
                            throw com.oliviadb.client.OliviaDbException.of(
                                    504,
                                    JSON.readTree("{\"type\":\"https://olivia-db.com/problems/outcome-unknown\","
                                            + "\"status\":504,\"detail\":\"" + detail + "\",\"retryable\":false}"));
                        }
                        throw com.oliviadb.client.OliviaDbException.of(
                                503,
                                JSON.readTree("{\"type\":\"https://olivia-db.com/problems/unavailable\","
                                        + "\"status\":503,\"detail\":\"" + refused + "\",\"retryable\":true}"));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                        throw new IllegalStateException(e);
                    }
                }
            };
            var err = assertThrows(
                    com.oliviadb.client.OliviaDbException.OutcomeUnknownException.class,
                    () -> new V2Db(transport).transaction(t -> {
                        t.delete(Keys.of(new CustomerKey("C1")), Guards.none());
                        t.idempotencyKey("pay-1230");
                    }));
            assertEquals(true, String.valueOf(err).contains(refused), "sync dropFirst=" + dropFirst + ": " + err);

            JsonTransport asyncTransport = new JsonTransport() {
                int sent;

                @Override
                public JsonNode request(String method, String path, Object body) {
                    throw new AssertionError("async path should use requestAsync");
                }

                @Override
                public java.util.concurrent.CompletableFuture<JsonNode> requestAsync(
                        String method, String path, Object body) {
                    sent++;
                    try {
                        if (sent == 1) {
                            String detail = dropFirst
                                    ? "connection reset"
                                    : "committed on this node, not confirmed by the standby";
                            return java.util.concurrent.CompletableFuture.failedFuture(
                                    com.oliviadb.client.OliviaDbException.of(
                                            504,
                                            JSON.readTree(
                                                    "{\"type\":\"https://olivia-db.com/problems/outcome-unknown\","
                                                            + "\"status\":504,\"detail\":\"" + detail
                                                            + "\",\"retryable\":false}")));
                        }
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                com.oliviadb.client.OliviaDbException.of(
                                        503,
                                        JSON.readTree("{\"type\":\"https://olivia-db.com/problems/unavailable\","
                                                + "\"status\":503,\"detail\":\"" + refused
                                                + "\",\"retryable\":true}")));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                        return java.util.concurrent.CompletableFuture.failedFuture(e);
                    }
                }
            };
            var conn = new Conn(asyncTransport);
            var body = JSON.createObjectNode().put("idempotency_key", "pay-1230-async");
            body.putArray("ops");
            Throwable asyncErr = null;
            try {
                conn.txnAsync(body).get(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                asyncErr = e.getCause();
            }
            assertEquals(
                    true,
                    asyncErr instanceof com.oliviadb.client.OliviaDbException.OutcomeUnknownException,
                    "async dropFirst=" + dropFirst + ": " + asyncErr);
            assertEquals(
                    true,
                    String.valueOf(asyncErr).contains(refused),
                    "async text dropFirst=" + dropFirst + ": " + asyncErr);
        }
    }
}
