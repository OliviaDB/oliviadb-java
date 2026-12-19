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
import java.nio.file.Files;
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

    // OliviaDB/oliviadb#621: the refusals are the subclasses the HTTP client throws for the same status
    // (OliviaDbException.of), so a catch of ConflictException or NotFoundException works in both.
    @Test
    void refusalsAreTheSubclassesOfTheHttpClient() {
        try (Embedded store = Embedded.open(SCHEMA)) {
            EmbeddedClient a = store.freshTenant("svc");
            Map<String, Object> fields = Map.of("count", 1, "label", "x", "note", "n");
            a.request("POST", "/v1/aggregates/Shelf/A1", Map.of("fields", fields));
            OliviaDbException conflict = assertThrows(
                    OliviaDbException.ConflictException.class,
                    () -> a.request("POST", "/v1/aggregates/Shelf/A1", Map.of("fields", fields)));
            assertEquals(409, conflict.status());
            assertThrows(
                    OliviaDbException.NotFoundException.class,
                    () -> a.request("GET", "/v1/aggregates/Shelf/NOPE", null));
            assertThrows(
                    OliviaDbException.ForbiddenException.class,
                    () -> a.request("PATCH", "/v1/aggregates/Shelf/A1", Map.of("fields", Map.of("note", "y"))));
        }
    }

    /** The child JVM of {@link #aStoreLeftOpenIsClosedWhenTheJvmEnds}: opens a store and does not close it. */
    public static final class LeaveOpen {
        public static void main(String[] args) {
            Embedded store = Embedded.open(SCHEMA);
            store.freshTenant("svc");
            System.out.println(ProcessHandle.current().pid());
        }
    }

    // OliviaDB/oliviadb#622: a store that is not closed does not outlive the JVM.
    @Test
    void aStoreLeftOpenIsClosedWhenTheJvmEnds() throws Exception {
        assumeTrue(Embedded.available());
        Process p = new ProcessBuilder(
                        java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java")
                                .toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        LeaveOpen.class.getName())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        assertEquals(0, p.waitFor(), out);
        String pid = out.lines().reduce((a, b) -> b).orElseThrow();
        try (var left = Files.list(java.nio.file.Path.of(System.getProperty("java.io.tmpdir")))) {
            assertEquals(
                    java.util.List.of(),
                    left.map(f -> f.getFileName().toString())
                            .filter(n -> n.startsWith("oliviadb-embedded-" + pid + "-"))
                            .toList());
        }
    }

    @Test
    void openRemovesIdleStoresOfGoneProcessesAndNoOthers() throws Exception {
        java.nio.file.Path tmp = Files.createTempDirectory("olv-stale-");
        long dead = new ProcessBuilder("true").start().pid();
        // wait until that process is gone
        for (int i = 0; i < 200 && ProcessHandle.of(dead).isPresent(); i++) {
            Thread.sleep(10);
        }
        long me = ProcessHandle.current().pid();
        java.time.Instant now = java.time.Instant.now();
        java.nio.file.Path idleDead = store(
                tmp,
                "oliviadb-embedded-" + dead + "-1",
                now.minus(Embedded.STALE).minusSeconds(60));
        java.nio.file.Path recentDead = store(tmp, "oliviadb-embedded-" + dead + "-2", now.minusSeconds(1));
        java.nio.file.Path idleLive = store(
                tmp, "oliviadb-embedded-" + me + "-3", now.minus(Embedded.STALE).minusSeconds(60));
        java.nio.file.Path other =
                store(tmp, "oliviadb-embedded-lib-4", now.minus(Embedded.STALE).minusSeconds(60));
        assertEquals(1, Embedded.removeStaleStores(tmp, now));
        assertFalse(Files.exists(idleDead), "a gone process's idle store is removed");
        assertTrue(Files.exists(recentDead), "a recent one may be in use from another PID namespace");
        assertTrue(Files.exists(idleLive), "a running process's store stays");
        assertTrue(Files.exists(other), "what is not a store stays");
    }

    private static java.nio.file.Path store(java.nio.file.Path tmp, String name, java.time.Instant modified)
            throws java.io.IOException {
        java.nio.file.Path d = Files.createDirectory(tmp.resolve(name));
        Files.writeString(d.resolve("f"), "x");
        Files.setLastModifiedTime(d, java.nio.file.attribute.FileTime.from(modified));
        return d;
    }

    @Test
    void aRouteTheEngineDoesNotHaveNamesTheEmbeddedLimit() {
        // OliviaDB/oliviadb#623: the change stream and agent memory answered a bare 404 "no native route ...".
        try (Embedded store = Embedded.open(SCHEMA)) {
            EmbeddedClient c = store.freshTenant("svc");
            OliviaDbException changes =
                    assertThrows(OliviaDbException.class, () -> c.request("GET", "/v1/changes?from=start", null));
            assertEquals(404, changes.status());
            assertTrue(changes.detail().contains("change stream"), changes.getMessage());
            assertTrue(changes.detail().contains("embedded mode")
                    && changes.detail().contains("server"));
            OliviaDbException memory = assertThrows(
                    OliviaDbException.class, () -> c.request("POST", "/v1/memory/recall", Map.of("query", "x")));
            assertTrue(memory.detail().contains("agent memory"), memory.getMessage());
            // A node that does not exist keeps the engine's own answer.
            OliviaDbException node =
                    assertThrows(OliviaDbException.class, () -> c.request("GET", "/v1/aggregates/Shelf/NOPE", null));
            assertFalse(node.detail().contains("embedded mode"), node.getMessage());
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
