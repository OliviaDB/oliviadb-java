// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Spec schema.md 6.4: the key of a one-node write is the header {@code Idempotency-Key}, and a write under a key
 * that got no answer may be sent again (OliviaDB/oliviadb#322). The server's answers are written from the spec.
 */
class KeyedWritesTest {
    record Account() {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "old")
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account());

    record AccountPath(Path path) implements NodePath<Account>, CanDelete {
        public ModelType<Account> type() {
            return ACCOUNT;
        }
    }

    static final ModelType<Account> SHELF = ModelType.<Account>of("Shelf", "old")
            .field(1, "label", FieldType.TEXT)
            .build(row -> new Account());

    record ShelfPath(Path path) implements NodePath<Account>, CanDelete {
        public ModelType<Account> type() {
            return SHELF;
        }
    }

    @Test
    void aKeyedDeleteIsSentAgainUnderItsKeyAndAPlainOneHasNone() throws Exception {
        List<String> keys = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/aggregates/", x -> {
            x.getRequestBody().readAllBytes();
            keys.add(x.getRequestHeaders().getFirst("idempotency-key"));
            boolean lost = keys.size() == 1;
            byte[] answer = (lost
                            ? "{\"type\":\"https://olivia-db.com/problems/outcome-unknown\",\"status\":504}"
                            : "{\"version\":9,\"deleted\":1,\"replayed\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(lost ? 504 : 200, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("test")
                .retries(0)
                .build()) {
            Db db = new Db(client);
            var account = new AccountPath(Path.root("Account").key("A1"));
            assertEquals(Boolean.TRUE, db.idempotent("del-1").delete(account).replayed());
            assertEquals(List.of("del-1", "del-1"), keys);
            keys.clear();
            keys.add("first");
            db.delete(account);
            assertNull(keys.get(1), "a write without a key sends none");
            assertThrows(IllegalArgumentException.class, () -> db.idempotent(""));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> db.idempotent("\u03a9").delete(account));
        } finally {
            server.stop(0);
        }
    }
}
