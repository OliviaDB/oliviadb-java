// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#212: the aggregates in the JVM through the JNI library. The expected answers follow
 * from the schema below and the documented routes (docs/network-api.md of the core repository): a created
 * node is 201 and reads back, a node of another tenant is 404, a field outside the profile's grant is
 * 403 and is the exception the HTTP client throws. With {@code OLIVIADB_REQUIRE_EMBEDDED=1} (CI) a
 * missing library fails the tests instead of skipping them.
 */
class EmbeddedTest {
    static final String SCHEMA = """
            schema ledger version 1
            aggregate Shelf {
              key id: string(4)
              1 count: int32
              2 label: string(20)
              3 note: string(20)
            }
            profile svc for service "svc" {
              txn scope cross
              get Shelf/{id}
              insert Shelf
              update Shelf/{id} fields(count, label)
              list Shelf limit 50
            }
            """;

    record Shelf(String id, int count, String label) {}

    static final ModelType<Shelf> SHELF = ModelType.<Shelf>of("Shelf", "sha256:00")
            .key("id", FieldType.string(4))
            .field(1, "count", FieldType.INT32)
            .optional(2, "label", FieldType.string(20))
            .build(r -> new Shelf(r.str("id"), r.int32("count"), String.valueOf(r.opt("label", String.class))));

    record ShelfPath(Path path) implements NodePath<Shelf>, CanGet {
        @Override
        public ModelType<Shelf> type() {
            return SHELF;
        }
    }

    @BeforeAll
    static void library() {
        if ("1".equals(System.getenv("OLIVIADB_REQUIRE_EMBEDDED"))) {
            assertTrue(Embedded.available(), "OLIVIADB_REQUIRE_EMBEDDED=1 and the embedded library is not found");
        } else {
            assumeTrue(Embedded.available(), "the embedded library is not found (OLIVIADB_EMBEDDED_LIB)");
        }
    }

    @Test
    void requestsAreAnsweredAsTheServerAnswersAndTenantsAreApart() {
        try (Embedded store = Embedded.open(SCHEMA)) {
            EmbeddedClient a = store.freshTenant("svc");
            EmbeddedClient b = store.freshTenant("svc");
            assertNotEquals(a.tenant(), b.tenant());
            Map<String, Object> fields = Map.of("count", 1, "label", "x", "note", "n");
            assertEquals(
                    201,
                    a.exchange("POST", "/v1/aggregates/Shelf/A1", Map.of("fields", fields))
                            .status());
            assertEquals(
                    1,
                    a.request("GET", "/v1/aggregates/Shelf/A1", null)
                            .path("fields")
                            .path("count")
                            .asInt());
            OliviaDbException missing =
                    assertThrows(OliviaDbException.class, () -> b.request("GET", "/v1/aggregates/Shelf/A1", null));
            assertEquals(404, missing.status());
            OliviaDbException denied = assertThrows(
                    OliviaDbException.class,
                    () -> a.request("PATCH", "/v1/aggregates/Shelf/A1", Map.of("fields", Map.of("note", "y"))));
            assertEquals(403, denied.status());
        }
    }

    @Test
    void theTypedDbRunsOverTheEmbeddedClient() {
        try (Embedded store = Embedded.open(SCHEMA)) {
            EmbeddedClient c = store.freshTenant("svc");
            Map<String, Object> fields = Map.of("count", 7, "label", "typed", "note", "n");
            c.request("POST", "/v1/aggregates/Shelf/B2", Map.of("fields", fields));
            Shelf s = new Db(c).get(new ShelfPath(Path.root("Shelf").key("B2"))).send();
            assertEquals(new Shelf("B2", 7, "typed"), s);
        }
    }

    @Test
    void ndjsonFixturesLoadAndABadLineIsAnError() {
        try (Embedded store = Embedded.open(SCHEMA)) {
            EmbeddedClient c = store.freshTenant("svc");
            long n = c.loadNdjson(
                    "{\"op\":\"insert\",\"path\":\"Shelf/C3\",\"fields\":{\"count\":3,\"label\":\"n\",\"note\":\"m\"}}\n");
            assertEquals(1, n);
            JsonNode v = c.request("GET", "/v1/aggregates/Shelf/C3", null);
            assertEquals("n", v.path("fields").path("label").asText());
            assertThrows(EmbeddedException.class, () -> c.loadNdjson("{not json}\n"));
        }
    }

    @Test
    void aRefusedSchemaAndAClosedStoreAreErrors() {
        assertThrows(EmbeddedException.class, () -> Embedded.open("schema"));
        Embedded store = Embedded.open(SCHEMA);
        EmbeddedClient c = store.freshTenant("svc");
        store.close();
        store.close(); // twice does nothing
        EmbeddedException e =
                assertThrows(EmbeddedException.class, () -> c.request("GET", "/v1/aggregates/Shelf/A1", null));
        assertTrue(e.getMessage().contains("closed"), e.getMessage());
    }
}
