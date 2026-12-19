// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.AddedField;
import com.oliviadb.client.dsl.Bound;
import com.oliviadb.client.dsl.CanCheck;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.client.dsl.Where;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code check} and {@code updateAs} on the template (OliviaDB/oliviadb#251) and the mapping of a
 * version that is too old (HTTP 410) at commit (OliviaDB/oliviadb#250), against a local stand-in
 * for the transaction route; the request bodies are the spec's {@code sdk-dsl.md} transaction
 * operations ({@code check}, {@code update} with {@code as}).
 */
class AggregateTemplateTxnTest {
    record Account() {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "old")
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account());
    static final AddedField<Account, Long> BALANCE = new AddedField<>("balance", FieldType.INT64);

    static class Check extends Where {
        Check balance(Order cmp, long v) {
            compare("balance", cmp, v);
            return this;
        }
    }

    static class Add extends Patch {
        Add addBalance(long v) {
            putAdd("balance", v);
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

    final ObjectMapper json = new ObjectMapper();
    final AtomicReference<JsonNode> asked = new AtomicReference<>();
    volatile int status = 200;
    volatile String answer =
            "{\"version\":5,\"results\":[{\"op\":\"check\"},{\"op\":\"update\",\"values\":{\"balance\":70}}]}";
    HttpServer server;
    OliviaDbClient client;
    Db db;
    AggregateTemplate<Db> template;
    AggregateTransactionManager manager;
    final AccountPath account = new AccountPath(Path.root("Account").key("A1"));

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/txn", x -> {
            asked.set(json.readTree(x.getRequestBody()));
            byte[] body = answer.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .build();
        db = new Db(client);
        template = new AggregateTemplate<>(db);
        manager = new AggregateTransactionManager(db);
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    @Test
    void checkAndUpdateAsAreOneTransactionAndTheValueIsReadAfterCommit() throws Exception {
        var tx = new TransactionTemplate(manager);
        Bound<Long> bound = tx.execute(s -> {
            template.check(account, w -> w.balance(Where.Order.GE, 0));
            Bound<Long> b = template.updateAs(account, p -> p.addBalance(-30), BALANCE);
            var early = assertThrows(IllegalStateException.class, b::value);
            assertTrue(early.getMessage().contains("after the outermost transaction commits"), early.getMessage());
            return b;
        });
        assertEquals(70L, bound.value());
        assertEquals(json.readTree("""
                {"ops":[{"op":"check","path":"Account/A1","where":{"balance":{"ge":0}}},
                {"op":"update","path":"Account/A1","add":{"balance":-30},"as":{"b1":"balance"}}]}
                """), asked.get());
    }

    @Test
    void updateAsOutsideATransactionIsATransactionOfItsOwn() {
        answer = "{\"version\":5,\"results\":[{\"op\":\"update\",\"values\":{\"balance\":9}}]}";
        Bound<Long> b = template.updateAs(account, p -> p.addBalance(-1), BALANCE);
        assertEquals(9L, b.value());
    }

    @Test
    void aCheckOutsideATransactionIsRefused() {
        var e = assertThrows(
                IllegalStateException.class, () -> template.check(account, w -> w.balance(Where.Order.GE, 0)));
        assertTrue(e.getMessage().contains("outside a transaction"), e.getMessage());
    }

    @Test
    void aFailedCheckIsAConditionFailure() {
        status = 412;
        answer = "{\"type\":\"precondition-failed\",\"field\":\"balance\",\"op\":\"ge\"}";
        var tx = new TransactionTemplate(manager);
        assertThrows(
                ConditionFailedException.class,
                () -> tx.executeWithoutResult(s -> template.check(account, w -> w.balance(Where.Order.GE, 100))));
    }

    // OliviaDB/oliviadb#558: the client's own refusal of a value (422, before any request) is the same
    // Spring exception inside a transaction as outside one.
    static final ModelType<Account> LABELLED = ModelType.<Account>of("Account", "old")
            .field(1, "label", FieldType.string(4))
            .build(row -> new Account());

    static class Label extends Patch {
        Label label(String v) {
            putSet("label", v);
            return this;
        }
    }

    record LabelPath(Path path) implements NodePath<Account>, CanUpdate<Label> {
        public ModelType<Account> type() {
            return LABELLED;
        }

        public Label patch() {
            return new Label();
        }
    }

    @Test
    void aClientSideLimitIsTheSameExceptionInAndOutsideATransaction() {
        var path = new LabelPath(Path.root("Account").key("A1"));
        var outside = assertThrows(
                org.springframework.dao.InvalidDataAccessApiUsageException.class,
                () -> template.update(path, p -> p.label("too long for four")));
        var tx = new TransactionTemplate(manager);
        var inside = assertThrows(
                org.springframework.dao.InvalidDataAccessApiUsageException.class,
                () -> tx.executeWithoutResult(s -> template.update(path, p -> p.label("too long for four"))));
        assertEquals(outside.getMessage(), inside.getMessage());
    }
}
