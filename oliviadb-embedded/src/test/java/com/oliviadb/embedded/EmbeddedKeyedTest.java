// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A one-node write under an idempotency key writes once in process, as it does over HTTP. */
class EmbeddedKeyedTest {
    private static final String SCHEMA = """
            schema keys version 1
            aggregate Account {
              key id: string(8)
              1 balance: int64
            }
            profile app for service "app" {
              consistency strong
              txn scope aggregate
              idempotency keep 1d
              get Account/{id}
              insert Account
              update Account/{id} fields(balance)
            }
            """;
    private static final String PATH = "/v1/aggregates/Account/kept";
    private static final Object OPEN = Map.of("fields", Map.of("balance", 0));
    private static final Object ADD = Map.of("add", Map.of("balance", 10));

    @BeforeEach
    void needsTheLibrary() {
        if (!"1".equals(System.getenv("OLIVIADB_REQUIRE_EMBEDDED"))) {
            assumeTrue(Embedded.available(), "the embedded library is not found (OLIVIADB_EMBEDDED_LIB)");
        }
    }

    @Test
    void aRepeatUnderAKeyWritesOnceAlsoAfterAReopen(@TempDir Path dir) {
        String key = "  a/b?c&d=e#f%20g+h'\" é  ";
        try (var store = Embedded.openAt(dir, SCHEMA)) {
            var client = store.client("t", "app");
            client.request("POST", PATH, OPEN);
            JsonNode first = client.requestKeyed("PATCH", PATH, ADD, key);
            assertFalse(first.get("replayed").asBoolean());
        }
        try (var store = Embedded.openAt(dir, SCHEMA)) {
            var client = store.client("t", "app");
            // the spaces around a header's value are not part of it
            assertTrue(client.requestKeyed("PATCH", PATH, ADD, key.strip())
                    .get("replayed")
                    .asBoolean());
            var other = assertThrows(
                    OliviaDbException.class,
                    () -> client.requestKeyed("PATCH", PATH, Map.of("add", Map.of("balance", 11)), key));
            assertEquals(409, other.status());
            assertFalse(other.getMessage().contains("a/b?c"), other.getMessage());
            assertEquals(
                    10, client.request("GET", PATH, null).at("/fields/balance").asInt());
        }
    }

    @Test
    void theEngineRefusesAHandleAsItKeepsNoReceipts() {
        try (var store = Embedded.open(SCHEMA)) {
            var client = store.client("t", "app");
            var refused = assertThrows(OliviaDbException.class, () -> client.requestHandled("POST", PATH, OPEN, "h-1"));
            assertTrue(refused.getMessage().contains("txn"), refused.getMessage());
        }
    }
}
