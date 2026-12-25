// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.JsonTransport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#320: an update with {@code returning} gives a handle that reads the node as the generated model
 * after the commit. The answer's shape is spec {@code native-protocol.md} 4.11 ({@code results[].values}).
 */
class ReturningTest {
    record Account(String id, long balance) {}

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "sha256:aa")
            .key("id", FieldType.TEXT)
            .field(1, "balance", FieldType.INT64)
            .build(row -> new Account(row.str("id"), row.int64("balance")));

    static class Add extends Patch {
        Add addBalance(long v) {
            putAdd("balance", v);
            return this;
        }
    }

    record AccountPath(Path path) implements NodePath<Account>, CanUpdate<Add> {
        public ModelType<Account> type() {
            return ACCOUNT;
        }

        public Add patch() {
            return new Add();
        }
    }

    static final class Fake implements JsonTransport {
        final List<JsonNode> bodies = new ArrayList<>();
        final JsonNode answer;

        Fake(String answer) throws Exception {
            this.answer = new ObjectMapper().readTree(answer);
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            bodies.add((JsonNode) body);
            return answer;
        }
    }

    @Test
    void theHandleReadsTheTypedModelAfterTheCommit() throws Exception {
        var f = new Fake("{\"version\":5,\"results\":[{\"op\":\"update\",\"path\":\"Account/A%2C1\","
                + "\"values\":{\"balance\":7}}]}");
        var h = new java.util.concurrent.atomic.AtomicReference<Returning<Account>>();
        Written w = new Db((JsonTransport) f)
                .txn(t -> h.set(t.update(
                        new AccountPath(Path.root("Account").key("A,1")),
                        a -> a.addBalance(5),
                        Guards.none().returning())));
        assertEquals(true, f.bodies.get(0).get("ops").get(0).get("returning").booleanValue());
        assertEquals(new Account("A,1", 7), h.get().in(w));
    }

    @Test
    void withoutReturningTheHandleSaysWhatToAsk() throws Exception {
        var f = new Fake("{\"version\":5,\"results\":[{\"op\":\"update\",\"path\":\"Account/A1\"}]}");
        var h = new java.util.concurrent.atomic.AtomicReference<Returning<Account>>();
        Written w = new Db((JsonTransport) f)
                .txn(t -> h.set(t.update(
                        new AccountPath(Path.root("Account").key("A1")), a -> a.addBalance(5), Guards.none())));
        assertThrows(IllegalStateException.class, () -> h.get().in(w));
    }
}
