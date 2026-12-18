// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#338, #339, #340, #341, #350: a write the client cannot express is refused, never
 * dropped; an impossible date is refused; a filtered page can be empty and still have a {@code next}.
 * Expected values follow from the contract (docs/network-api.md "Writes"; the ISO calendar;
 * native-protocol.md 4.6 for {@code limit} with {@code where}), not from this client's output.
 */
class SilentDataTest {
    record Acct(String number, long balance, String memo) {}

    static final ModelType<Acct> ACCT = ModelType.<Acct>of("Account", "sha256:00")
            .key("number", FieldType.TEXT)
            .field(1, "balance", FieldType.INT64)
            .optional(2, "memo", FieldType.TEXT)
            .build(r -> new Acct(r.str("number"), r.int64("balance"), r.opt("memo", String.class)));

    /** The same type with an update grant of {@code balance} only (code generated for 0.6). */
    static final ModelType<Acct> ACCT_BALANCE = ModelType.<Acct>of("Account", "sha256:00")
            .key("number", FieldType.TEXT)
            .field(1, "balance", FieldType.INT64)
            .optional(2, "memo", FieldType.TEXT)
            .granted("balance")
            .build(r -> new Acct(r.str("number"), r.int64("balance"), r.opt("memo", String.class)));

    record AcctBalancePath(Path path) implements NodePath<Acct>, CanGet, CanUpdate<Edit> {
        public ModelType<Acct> type() {
            return ACCT_BALANCE;
        }

        public Edit patch() {
            return new Edit();
        }
    }

    static class Edit extends Patch {
        Edit setBalance(long v) {
            putSet("balance", v);
            return this;
        }

        Edit setMemo(String v) {
            putSet("memo", v);
            return this;
        }

        Edit clearMemo() {
            putClear("memo");
            return this;
        }
    }

    record AcctPath(Path path) implements NodePath<Acct>, CanGet, CanUpdate<Edit> {
        public ModelType<Acct> type() {
            return ACCT;
        }

        public Edit patch() {
            return new Edit();
        }
    }

    record Accts(Path path) implements CollPath<Acct, Void>, CanList {
        public ModelType<Acct> type() {
            return ACCT;
        }
    }

    static final String NODE = "{\"path\":\"Account/a\",\"version\":7,\"type\":\"Account\",\"layout\":\"sha256:00\","
            + "\"key\":{\"number\":\"a\"},\"fields\":{\"balance\":10,\"memo\":\"hello\"}}";

    private interface Body {
        void run(Db db, List<JsonNode> txns) throws Exception;
    }

    /** A server that answers reads with the given bodies in turn (the last repeats) and records transactions. */
    private static void serve(List<String> reads, Body body) throws Exception {
        ObjectMapper json = new ObjectMapper();
        List<JsonNode> txns = new ArrayList<>();
        AtomicInteger n = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            String answer;
            if (x.getRequestURI().getPath().equals("/v1/txn")) {
                txns.add(json.readTree(x.getRequestBody()));
                answer = "{\"version\":8,\"results\":[]}";
            } else {
                answer = reads.get(Math.min(n.getAndIncrement(), reads.size() - 1));
            }
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build()) {
            body.run(new Db(client), txns);
        } finally {
            server.stop(0);
        }
    }

    // ---- #338 ----
    @Test
    void aPatchSetOfNullIsRefusedAtTheCallAndAnEmptyPatchIsNotSent() {
        assertThrows(NullPointerException.class, () -> new Edit().setMemo(null));
        assertThrows(IllegalArgumentException.class, () -> new Edit().body(ACCT));
        assertEquals(
                "{\"fields\":{\"memo\":null}}",
                new Edit().clearMemo().body(ACCT).toString());
    }

    @Test
    void updateCheckedClearsAnOptionalFieldSetToNull() throws Exception {
        serve(List.of(NODE), (db, txns) -> {
            var node = new AcctPath(Path.root("Account").key("a"));
            db.txn(t -> t.updateChecked(node, a -> new Acct(a.number(), a.balance(), null)));
            assertEquals(
                    new ObjectMapper()
                            .readTree("{\"ops\":[{\"op\":\"unchanged\",\"path\":\"Account/a\",\"since\":7},"
                                    + "{\"op\":\"update\",\"path\":\"Account/a\",\"fields\":{\"memo\":null}}]}"),
                    txns.get(0));
        });
    }

    // ---- #339 ----
    @Test
    void updateCheckedRefusesAChangedKeyInsteadOfDroppingIt() throws Exception {
        serve(List.of(NODE), (db, txns) -> {
            var node = new AcctPath(Path.root("Account").key("a"));
            var e = assertThrows(
                    IllegalArgumentException.class,
                    () -> db.txn(t -> t.updateChecked(node, a -> new Acct("B2", a.balance(), a.memo()))));
            assertTrue(e.getMessage().contains("number cannot be changed"), e.getMessage());
            assertTrue(txns.isEmpty(), "nothing is sent");
        });
    }

    @Test
    void updateCheckedRefusesAFieldTheGrantDoesNotListBeforeSending() throws Exception {
        serve(List.of(NODE), (db, txns) -> {
            var node = new AcctBalancePath(Path.root("Account").key("a"));
            var e = assertThrows(
                    IllegalArgumentException.class,
                    () -> db.txn(t -> t.updateChecked(node, a -> new Acct(a.number(), a.balance(), "other"))));
            assertTrue(e.getMessage().contains("memo is not a field the profile lets update"), e.getMessage());
            assertTrue(txns.isEmpty(), "nothing is sent");
            // A granted field goes through.
            db.txn(t -> t.updateChecked(node, a -> new Acct(a.number(), 11, a.memo())));
            assertEquals(1, txns.size());
        });
    }

    // ---- #343 ----
    @Test
    void aPathOfTheSameTypeWithAnotherKeyIsRefusedForAModelsKey() {
        Path.of("Account/a").requireKey("a");
        Path.of("Account/a~02").requireKey("a");
        assertThrows(
                IllegalArgumentException.class, () -> Path.of("Account/OTHER").requireKey("a"));
        assertThrows(IllegalArgumentException.class, () -> Path.of("Account/ab").requireKey("a"));
        assertThrows(
                IllegalArgumentException.class,
                () -> Path.of("Customer/C1/Account/OTHER").requireKey("a"));
    }

    // ---- #350 ----
    @Test
    void aRequiredFieldGivenAsNullIsRefusedNotLeftOut() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ModelType.encode(
                        ACCT.decl(),
                        java.util.Collections.singletonMap("balance", null),
                        new ObjectMapper().createObjectNode()));
        // An optional one is still left out of an insert.
        assertTrue(ModelType.encode(
                        ACCT.decl(),
                        java.util.Collections.singletonMap("memo", null),
                        new ObjectMapper().createObjectNode())
                .isEmpty());
    }

    // ---- #340 ----
    @Test
    void allAndPagesGoOnOverAnEmptyPageThatHasANext() throws Exception {
        String empty1 = "{\"nodes\":[],\"next\":\"c1\",\"version\":7}";
        String empty2 = "{\"nodes\":[],\"next\":\"c2\",\"version\":7}";
        String last = "{\"nodes\":[" + NODE + "],\"version\":7}";
        serve(List.of(empty1, empty2, last), (db, txns) -> {
            var all = new ArrayList<Acct>();
            db.list(new Accts(Path.root("Account"))).limit(1).all().forEach(all::add);
            assertEquals(1, all.size());
        });
        serve(List.of(empty1, empty2, last), (db, txns) -> {
            int pages = 0;
            for (Page<Acct> p :
                    db.list(new Accts(Path.root("Account"))).limit(1).pages()) {
                pages++;
            }
            assertEquals(3, pages);
        });
    }

    // ---- #341 ----
    @Test
    void impossibleDatesAndTimestampsAreNotValues() {
        ObjectMapper m = new ObjectMapper();
        for (String s : List.of("2026-02-31", "2025-02-29", "2026-04-31", "2026-13-01", "2026-00-10")) {
            assertNull(Values.DATE.apply(m.getNodeFactory().textNode(s)), s);
        }
        for (String s : List.of("2026-02-31T10:00:00Z", "2026-01-01T24:61:99Z", "2026-01-01T23:59:60Z")) {
            assertNull(Values.instant(s), s);
        }
        assertEquals(Instant.parse("2026-01-01T23:59:59Z"), Values.instant("2026-01-01T23:59:59Z"));
        assertEquals(Map.of(), Map.of());
    }
}
