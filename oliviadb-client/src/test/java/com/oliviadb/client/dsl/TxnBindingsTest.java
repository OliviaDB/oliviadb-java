// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TxnBindingsTest {
    record Account() {}

    record Entry() {}

    record Fields(String memo) {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "old")
            .field(1, "next_seq", FieldType.INT64)
            .build(row -> new Account());
    static final ModelType<Entry> ENTRY = ModelType.<Entry>of("Account/Entry", "old")
            .key("seq", FieldType.INT64)
            .field(1, "memo", FieldType.TEXT)
            .build(row -> new Entry());
    static final AddedField<Account, Long> NEXT_SEQ = new AddedField<>("next_seq", FieldType.INT64);

    static class Check extends Where {
        Check nextSeq(Order cmp, long value) {
            compare("next_seq", cmp, value);
            return this;
        }
    }

    static class Add extends Patch {
        Add addNextSeq(long value) {
            putAdd("nextSeq", value);
            return this;
        }
    }

    record AccountPath(Path path) implements NodePath<Account>, CanCheck<Check>, CanUpdate<Add> {
        public ModelType<Account> type() {
            return ACCOUNT;
        }

        public Check where() {
            return new Check();
        }

        public Add patch() {
            return new Add();
        }
    }

    record Entries(Path path) implements CollPath<Entry, Void>, CanInsertBound<Long, Fields> {
        public ModelType<Entry> type() {
            return ENTRY;
        }
    }

    /** spec schema.md 6.4: a repeat after an erasure is a committed write whose values are gone. */
    @Test
    void aReplayAfterAnErasureCommitsAndItsBoundValueSaysItIsNotThere() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/txn", x -> {
            x.getRequestBody().readAllBytes();
            requests.incrementAndGet();
            byte[] answer = ("{\"version\":10,\"results\":[{\"op\":\"update\",\"path\":\"Account/A1\"},"
                            + "{\"op\":\"insert\",\"path\":\"Account/A1/Entry/7\"}],\"replayed\":true,"
                            + "\"erased\":true,\"results_omitted\":true,\"request_compared\":false}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build()) {
            var account = new AccountPath(Path.root("Account").key("A1"));
            var entries = new Entries(account.path().child("Entry"));
            var done = new Db(client).txnValue(tx -> {
                Bound<Long> key = tx.updateAs(account, p -> p.addNextSeq(1), NEXT_SEQ);
                tx.insert(entries, key, new Fields("allocated"));
                return key;
            });
            assertEquals(10, done.written().version());
            assertTrue(done.written().resultsOmitted());
            assertThrows(
                    OliviaDbException.OutcomeUnknownException.class,
                    () -> done.value().value());
            assertEquals(1, requests.get(), "a committed write is not sent again");
        } finally {
            server.stop(0);
        }
    }

    /** The transaction is committed: a bound value that cannot be read is said by value(), not by the commit. */
    @Test
    void aBoundValueThatCannotBeReadDoesNotFailTheCommittedTransaction() throws Exception {
        for (String values : new String[] {",\"values\":{\"next_seq\":\"many\"}", ""}) {
            AtomicInteger requests = new AtomicInteger();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/txn", x -> {
                x.getRequestBody().readAllBytes();
                requests.incrementAndGet();
                byte[] answer = ("{\"version\":10,\"results\":[{\"op\":\"update\"" + values + "}]}")
                        .getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(200, answer.length);
                x.getResponseBody().write(answer);
                x.close();
            });
            server.start();
            try (OliviaDbClient client = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .apiKey("test")
                    .build()) {
                var account = new AccountPath(Path.root("Account").key("A1"));
                var done = new Db(client).txnValue(tx -> tx.updateAs(account, p -> p.addNextSeq(1), NEXT_SEQ));
                assertEquals(10, done.written().version());
                var e = assertThrows(DecodeException.class, () -> done.value().value());
                assertTrue(
                        e.getMessage()
                                .startsWith("the change is committed at version 10 and must not be repeated; "
                                        + "its returned value cannot be read: "),
                        e.getMessage());
                assertEquals(1, requests.get());
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void checkAndBoundInsertUseOneTransactionAndCheckFailuresAreNotRetried() throws Exception {
        AtomicReference<JsonNode> asked = new AtomicReference<>();
        AtomicInteger requests = new AtomicInteger();
        ObjectMapper json = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/txn", x -> {
            asked.set(json.readTree(x.getRequestBody()));
            boolean first = requests.incrementAndGet() == 1;
            byte[] answer = (first
                            ? "{\"version\":10,\"results\":[{\"op\":\"check\"},{\"op\":\"update\",\"values\":{\"next_seq\":7}},{\"op\":\"insert\"}]}"
                            : "{\"type\":\"precondition-failed\",\"field\":\"next_seq\",\"op\":\"ge\"}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(first ? 200 : 412, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build()) {
            Db db = new Db(client);
            var account = new AccountPath(Path.root("Account").key("A1"));
            var entries = new Entries(account.path().child("Entry"));
            var answer = db.txnValue(tx -> {
                tx.check(account, w -> w.nextSeq(Where.Order.GE, 0));
                Bound<Long> key = tx.updateAs(account, p -> p.addNextSeq(1), NEXT_SEQ);
                tx.insert(entries, key, new Fields("allocated"));
                return key;
            });
            assertEquals(7L, answer.value().value());
            assertEquals(json.readTree("""
                    {"ops":[{"op":"check","path":"Account/A1","where":{"next_seq":{"ge":0}}},
                    {"op":"update","path":"Account/A1","add":{"next_seq":1},"as":{"b1":"next_seq"}},
                    {"op":"insert","path":"Account/A1/Entry/$b1","fields":{"memo":"allocated"}}]}
                    """), asked.get());
            var failure = assertThrows(
                    OliviaDbException.PreconditionFailedException.class,
                    () -> db.txn(tx -> {
                        tx.unchangedSince(account, 10);
                        tx.check(account, w -> w.nextSeq(Where.Order.GE, 100));
                    }));
            assertEquals("next_seq", failure.field().orElseThrow());
            assertEquals(2, requests.get(), "a check is not retried even with an unchanged op");
        } finally {
            server.stop(0);
        }
    }
}
