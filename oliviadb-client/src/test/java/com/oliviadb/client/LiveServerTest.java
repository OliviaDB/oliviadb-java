// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.InsertedMany;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.client.dsl.Path;
import java.net.URI;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Against a live server that the test starts itself (tools/spawn-server.py; needs the server
 * tools/test-server.sh built from a core): insertMany (#117: chunks, the outcome of every node,
 * stop on the first failure against concurrency; the sdk profile bounds a transaction at 4
 * records), the 413 of a body or a frame over the limit that is not an unknown outcome (#175),
 * a server killed and started again (#158), and the pages of a listing with a stored cursor
 * (#118). Expected values follow from the writes made here and from core docs/network-api.md.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+")
public class LiveServerTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A server of its own in a temporary directory; killed, by the pid of this process's child, on close. */
    static final class Spawned implements AutoCloseable {
        final java.nio.file.Path dir;
        final Integer maxFrame;
        Process proc;
        String url;
        String nativeAddr;

        Spawned(Integer maxFrame) throws Exception {
            this.dir = Files.createTempDirectory("oliviadb-live-");
            this.maxFrame = maxFrame;
            start();
            JsonNode info = JSON.readTree(dir.resolve("instance.json").toFile());
            url = info.get("url").asText();
            nativeAddr = info.get("native_addr").asText();
            waitHealthy();
        }

        void start() throws Exception {
            List<String> cmd = new ArrayList<>(List.of(
                    "python3",
                    java.nio.file.Path.of("..", "tools", "spawn-server.py")
                            .toAbsolutePath()
                            .normalize()
                            .toString(),
                    dir.toString()));
            if (maxFrame != null) {
                cmd.add("--max-frame");
                cmd.add(maxFrame.toString());
            }
            proc = new ProcessBuilder(cmd)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            for (int i = 0; i < 200 && !Files.exists(dir.resolve("instance.json")); i++) {
                Thread.sleep(50);
            }
            assertTrue(Files.exists(dir.resolve("instance.json")), "spawn-server.py wrote no instance.json");
        }

        void waitHealthy() throws Exception {
            long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (System.nanoTime() < end) {
                try (NativeClient c = nativeClient()) {
                    return;
                } catch (RuntimeException e) {
                    Thread.sleep(100);
                }
            }
            fail("the spawned server did not answer");
        }

        NativeClient nativeClient() {
            String[] a = nativeAddr.split(":");
            return NativeClient.connectTls(
                    a[0], Integer.parseInt(a[1]), tls(), "token", System.getenv("OLIVIADB_API_KEY"));
        }

        NativeClient.TlsOptions tls() {
            return new NativeClient.TlsOptions().caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_CA_FILE")));
        }

        OliviaDbClient http(Duration retryFor) {
            return OliviaDbClient.builder(URI.create(url))
                    .apiKey(System.getenv("OLIVIADB_API_KEY"))
                    .retryFor(retryFor)
                    .build();
        }

        void kill() throws Exception {
            if (proc != null) {
                proc.destroyForcibly();
                proc.waitFor();
                proc = null;
            }
        }

        @Override
        public void close() throws Exception {
            kill();
            try (var files = Files.walk(dir)) {
                files.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> p.toFile().delete());
            }
        }
    }

    // The sdk schema's Shelf (tools/sdk.olv): key id, 1 label, 2 count.
    public record Shelf(String id, String label, int count) {}

    public record NewShelf(String id, String label, int count) {}

    static final ModelType<Shelf> SHELF = ModelType.<Shelf>of("Shelf", "sha256:s")
            .key("id", FieldType.string(16))
            .field(1, "label", FieldType.string(40))
            .field(2, "count", FieldType.INT32)
            .build(r -> new Shelf(r.str("id"), r.str("label"), r.int32("count")));

    public record Shelves(Path path) implements CollPath<Shelf, NewShelf>, CanInsert, CanList {
        @Override
        public ModelType<Shelf> type() {
            return SHELF;
        }
    }

    // The sdk schema's Vault (tools/sdk.olv): the profile redacts `secret`.
    public record Vault(String id, java.math.BigDecimal amount, int qty, java.math.BigDecimal secret) {}

    public record NewVault(String id, java.math.BigDecimal amount, int qty, java.math.BigDecimal secret) {}

    static final ModelType<Vault> VAULT = ModelType.<Vault>of("Vault", "sha256:v")
            .key("id", FieldType.string(16))
            .field(1, "amount", FieldType.decimal(9, 2))
            .field(2, "qty", FieldType.INT32)
            .field(3, "secret", FieldType.decimal(9, 2))
            .build(r -> new Vault(r.str("id"), r.decimal("amount"), r.int32("qty"), r.decimal("secret")));

    public record Vaults(Path path) implements CollPath<Vault, NewVault>, CanInsert, CanList {
        @Override
        public ModelType<Vault> type() {
            return VAULT;
        }
    }

    private static String tag() {
        return "j" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    @Test
    void insertManyCutsChunksAndTellsEveryNodesOutcome() throws Exception {
        try (Spawned s = new Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            String t = tag();
            Shelves coll = new Shelves(Path.root("Shelf"));
            java.util.function.BiFunction<String, Integer, List<NewShelf>> many = (k, n) -> {
                List<NewShelf> out = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    out.add(new NewShelf(t + k + i, "M", i));
                }
                return out;
            };
            // 10 nodes in chunks of 4: three transactions, all inserted.
            InsertedMany r = db.insertMany(coll, many.apply("m", 10), 4, 1);
            assertTrue(r.allInserted(), r.toString());
            // A chunk over the profile's bound of 4 records is refused whole (413 txn-too-large, nothing
            // applied) and is sent again in halves: every node is inserted (OliviaDB/oliviadb#269).
            InsertedMany big = db.insertMany(coll, many.apply("b", 5), 5, 1);
            assertTrue(big.allInserted(), big.toString());
            assertEquals(5L, big.inserted());
            // In order: the second chunk holds a node that exists, so it fails whole, the third is not sent.
            List<NewShelf> again = many.apply("n", 10);
            again.set(5, new NewShelf(t + "m3", "dup", 0));
            InsertedMany ordered = db.insertMany(coll, again, 4, 1);
            assertEquals(4L, ordered.inserted());
            assertTrue(ordered.items().get(4).sent());
            assertNotNull(ordered.items().get(4).error());
            assertFalse(ordered.items().get(8).sent());
            // Concurrent: every chunk is attempted, the failed one fails alone.
            List<NewShelf> conc = many.apply("q", 10);
            conc.set(5, new NewShelf(t + "m3", "dup", 0));
            InsertedMany parallel = db.insertMany(coll, conc, 4, 3);
            assertEquals(6L, parallel.inserted());
            assertNotNull(parallel.items().get(5).error());
            assertTrue(parallel.items().get(9).sent());
        }
    }

    /**
     * OliviaDB/oliviadb#114 on a live server: {@code find Shelf/Book by isbn} is answered by the unique
     * index book_by_isbn (tools/sdk.olv) over HTTP, the native protocol and the async native call, with
     * the same hit; a field with no index is 422, never a scan. The shelf and the isbn are the ones
     * written here.
     */
    @Test
    void findAsksATypeByAFieldOnEveryTransport() throws Exception {
        try (Spawned s = new Spawned(null)) {
            OliviaDbClient h = s.http(Duration.ofSeconds(5));
            h.request("POST", "/v1/aggregates/Shelf/s1", Map.of("fields", Map.of("label", "L", "count", 1)));
            h.request(
                    "POST",
                    "/v1/aggregates/Shelf/s1/Book/978-1",
                    Map.of("fields", Map.of("title", "T", "price", "1.50")));
            java.util.function.Consumer<JsonNode> hit = v -> {
                assertEquals("book_by_isbn", v.path("index").asText(), v.toString());
                assertEquals(1, v.path("results").size(), v.toString());
                assertEquals(
                        "Shelf/s1/Book/978-1",
                        v.path("results").get(0).path("path").asText());
            };
            hit.accept(h.find("Shelf/Book", List.of("isbn"), List.of("978-1"), Map.of()));
            hit.accept(h.findAsync("Shelf/Book", List.of("isbn"), List.of("978-1"), Map.of())
                    .get(10, java.util.concurrent.TimeUnit.SECONDS));
            var e = assertThrows(
                    OliviaDbException.class, () -> h.find("Shelf/Book", List.of("title"), List.of("T"), Map.of()));
            assertEquals(422, e.status());
            try (NativeClient n = s.nativeClient()) {
                var a = n.find("Shelf/Book", List.of("isbn"), List.of("978-1"), Map.of());
                assertEquals(200, a.status);
                hit.accept(a.body);
                var b = n.findAsync("Shelf/Book", List.of("isbn"), List.of("978-1"), Map.of())
                        .get(10, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, b.status);
                hit.accept(b.body);
                var err = assertThrows(
                        OliviaDbException.class, () -> n.find("Shelf/Book", List.of("title"), List.of("T"), Map.of()));
                assertEquals(422, err.status());
            }
        }
    }

    /**
     * OliviaDB/oliviadb#114 on a live server (native-protocol.md 4.7): exact totals, the pages
     * combined at one version, none for no value. The expected values are worked out from the counts
     * written here, not from the aggregate.
     */
    @Test
    void sumMinAndMaxOfAFieldAreExactAgainstTheServer() throws Exception {
        try (Spawned s = new Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            Shelves coll = new Shelves(Path.root("Shelf"));
            var count = new com.oliviadb.client.dsl.IntegerField<Shelf, Integer>("count", FieldType.INT32);
            var label = new com.oliviadb.client.dsl.OrderedField<Shelf, String>("label", FieldType.string(40));
            assertTrue(db.list(coll).sum(count).isEmpty(), "an empty listing has no sum");
            int[] counts = {5, -3, 2_000_000_000, 7};
            for (int i = 0; i < counts.length; i++) {
                db.insert(coll, new NewShelf("a" + i, "S", counts[i]));
            }
            long total = java.util.Arrays.stream(counts).asLongStream().sum();
            assertEquals(
                    java.math.BigInteger.valueOf(total),
                    db.list(coll).sum(count).orElseThrow());
            // One node examined per request: four pages, one total.
            assertEquals(
                    java.math.BigInteger.valueOf(total),
                    db.list(coll).limit(1).sum(count).orElseThrow());
            assertEquals(
                    java.util.Arrays.stream(counts).max().getAsInt(),
                    db.list(coll).max(count).orElseThrow());
            assertEquals(
                    java.util.Arrays.stream(counts).min().getAsInt(),
                    db.list(coll).limit(1).min(count).orElseThrow());
            assertEquals("S", db.list(coll).min(label).orElseThrow());
        }
    }

    /**
     * OliviaDB/oliviadb#114: a mask never leaks through an aggregate. The sdk profile redacts
     * Vault.secret (tools/sdk.olv): a sum of one node would be its value, so the server answers 403
     * for sum, min and max of it, while the unmasked field of the same listing is summed. The
     * generated code has no handle for a masked field, so the handle is made by hand here.
     */
    @Test
    void sumMinAndMaxOfAMaskedFieldAreRefusedWith403() throws Exception {
        try (Spawned s = new Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            Vaults coll = new Vaults(Path.root("Vault"));
            db.insert(coll, new NewVault("v1", new java.math.BigDecimal("1.50"), 2, new java.math.BigDecimal("9.99")));
            db.insert(coll, new NewVault("v2", new java.math.BigDecimal("2.25"), 3, new java.math.BigDecimal("0.01")));
            var qty = new com.oliviadb.client.dsl.IntegerField<Vault, Integer>("qty", FieldType.INT32);
            assertEquals(java.math.BigInteger.valueOf(5), db.list(coll).sum(qty).orElseThrow());
            var secret = new com.oliviadb.client.dsl.DecimalField<Vault>("secret", FieldType.decimal(9, 2));
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, () -> db.list(coll).sum(secret))
                            .status());
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, () -> db.list(coll).min(secret))
                            .status());
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, () -> db.list(coll).max(secret))
                            .status());
            assertEquals(
                    403,
                    assertThrows(
                                    OliviaDbException.class,
                                    () -> db.list(coll).limit(1).sum(secret))
                            .status());
        }
    }

    @Test
    void aLargeBodyIsNotHeldUpWaitingForA100Continue() throws Exception {
        // The server does not send 100 Continue over HTTP/2 and the JDK waits for it (5 s alone, the whole
        // request timeout under load: a 800 KB chat of LangChain4j came back "outcome unknown").
        try (Spawned s = new Spawned(null)) {
            OliviaDbClient c = s.http(Duration.ofSeconds(60));
            var body = JSON.createObjectNode();
            body.putArray("namespace").add("big");
            body.put("key", "k");
            body.putObject("value").put("c", "x".repeat(300_000));
            c.request("POST", "/v1/state/put", body); // connection and TLS set up
            long t = System.nanoTime();
            c.request("POST", "/v1/state/put", body);
            long ms = (System.nanoTime() - t) / 1_000_000;
            assertTrue(ms < 2500, "a 300 KB put took " + ms + " ms");
        }
    }

    @Test
    void aBodyOverTheLimitIsA413AndNotAnUnknownOutcome() throws Exception {
        try (Spawned s = new Spawned(null)) {
            OliviaDbClient c = s.http(Duration.ofSeconds(5));
            var body = JSON.createObjectNode();
            body.putArray("namespace").add("big");
            body.put("key", "k");
            body.putObject("value").put("c", "x".repeat(2 << 20));
            OliviaDbException e = assertThrows(OliviaDbException.class, () -> c.request("POST", "/v1/state/put", body));
            assertEquals(413, e.status(), e.toString());
            assertFalse(e instanceof OliviaDbException.OutcomeUnknownException, e.toString());
        }
        try (Spawned s = new Spawned(4096)) {
            NativePool pool =
                    NativePool.tls(List.of(s.nativeAddr), s.tls(), "token", System.getenv("OLIVIADB_API_KEY"), 1);
            var body = JSON.createObjectNode();
            body.putObject("fields").put("label", "x".repeat(10_000)).put("count", 1);
            OliviaDbException e = assertThrows(OliviaDbException.class, () -> pool.write("POST", "Shelf/big1", body));
            assertEquals(413, e.status(), e.toString());
            assertFalse(e instanceof OliviaDbException.OutcomeUnknownException, e.toString());
            // The connection goes on: a request that fits.
            var ok = JSON.createObjectNode();
            ok.putObject("fields").put("label", "ok").put("count", 1);
            assertEquals(201, pool.write("POST", "Shelf/small1", ok).status);
            pool.close();
        }
    }

    @Test
    void aKilledAndRestartedServerIsReachedAgain() throws Exception {
        try (Spawned s = new Spawned(null)) {
            List<ReconnectEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();
            NativePool pool = NativePool.tls(
                            List.of(s.nativeAddr), s.tls(), "token", System.getenv("OLIVIADB_API_KEY"), 1)
                    .backoff(Duration.ofMillis(50), Duration.ofMillis(400))
                    .retry(Duration.ZERO, 0) // one attempt per call: the waits between connects are measured
                    .onReconnect(events::add);
            var ok = JSON.createObjectNode();
            ok.putObject("fields").put("label", "before").put("count", 1);
            assertEquals(201, pool.write("POST", "Shelf/r1", ok).status);
            assertEquals(1, events.size());
            assertNull(events.get(0).failure());
            OliviaDbClient http = s.http(Duration.ofSeconds(30));
            assertEquals(
                    "r1",
                    http.request("GET", "/v1/aggregates/Shelf/r1", null)
                            .path("key")
                            .path("id")
                            .asText());

            s.kill();
            // While it is down a request fails (no connection), each failed connect waits longer
            // than the one before (50 ms doubling, at most 400 ms here, jitter: between half and all)...
            // (the first request may still meet the old connection before the pool has seen it end:
            // go on until six connects have failed)
            for (int i = 0;
                    i < 30 && events.stream().filter(e -> e.failure() != null).count() < 6;
                    i++) {
                assertThrows(RuntimeException.class, () -> pool.get("Shelf/r1", java.util.Map.of()));
            }
            List<ReconnectEvent> failed =
                    events.stream().filter(e -> e.failure() != null).toList();
            assertEquals(6, failed.size(), events.toString());
            long[] base = {0, 50, 100, 200, 400, 400};
            for (int i = 0; i < failed.size(); i++) {
                long ms = failed.get(i).delay().toMillis();
                assertEquals(i + 1, failed.get(i).attempt());
                assertTrue(ms <= base[i] && ms >= base[i] / 2, "attempt " + (i + 1) + " waited " + ms + " ms");
            }
            assertTrue(failed.get(4).delay().compareTo(Duration.ofMillis(200)) >= 0, failed.toString());
            // ...and so does the HTTP client's (no node to move to: 503, retryable).
            OliviaDbException down =
                    assertThrows(OliviaDbException.class, () -> http.request("GET", "/v1/aggregates/Shelf/r1", null));
            assertEquals(503, down.status(), down.toString());
            s.start();
            // The same client objects are answered once the server is back, the data survived.
            long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            JsonNode got;
            while (true) {
                try {
                    got = http.request("GET", "/v1/aggregates/Shelf/r1", null);
                    break;
                } catch (RuntimeException e) {
                    assertTrue(System.nanoTime() < until, "no answer after the restart: " + e);
                    Thread.sleep(100);
                }
            }
            assertEquals("r1", got.path("key").path("id").asText());
            // The pool connects again by itself and the node written before the kill is there.
            long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (true) {
                try {
                    assertNotNull(pool.get("Shelf/r1", java.util.Map.of()));
                    break;
                } catch (RuntimeException e) {
                    assertTrue(System.nanoTime() < end, "no reconnect: " + e);
                    Thread.sleep(100);
                }
            }
            assertEquals(201, pool.write("POST", "Shelf/r2", ok).status);
            // The connect that worked is reported without a failure, after the failed ones, and the wait resets.
            ReconnectEvent last = events.get(events.size() - 1);
            assertNull(last.failure());
            assertTrue(last.attempt() > 6, events.toString());
            pool.close();
        }
    }

    @Test
    void pagesAreResumedFromAStoredCursor() throws Exception {
        try (Spawned s = new Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            // A server of its own: the listing holds exactly the shelves written here.
            Shelves entries = new Shelves(Path.root("Shelf"));
            for (String id : new String[] {"s04", "s10", "s11", "s12", "s13", "s14", "s99"}) {
                db.insert(entries, new NewShelf(id, "P", 1));
            }
            List<List<String>> all = new ArrayList<>();
            for (Page<Shelf> p : db.list(entries).limit(3).pages()) {
                all.add(p.nodes().stream().map(Shelf::id).toList());
            }
            assertEquals(List.of(List.of("s04", "s10", "s11"), List.of("s12", "s13", "s14"), List.of("s99")), all);
            // A walk that stops after two pages (a crash) keeps the second page's next.
            String stored = null;
            List<String> seen = new ArrayList<>();
            int n = 0;
            for (Page<Shelf> p : db.list(entries).limit(3).pages()) {
                p.nodes().forEach(e -> seen.add(e.id()));
                stored = p.next();
                if (++n == 2) {
                    break;
                }
            }
            assertEquals(List.of("s04", "s10", "s11", "s12", "s13", "s14"), seen);
            assertNotNull(stored);
            List<String> rest = new ArrayList<>();
            String last = "not null";
            for (Page<Shelf> p : db.list(entries).limit(3).resume(stored).pages()) {
                p.nodes().forEach(e -> rest.add(e.id()));
                last = p.next();
            }
            assertEquals(List.of("s99"), rest);
            assertNull(last);
        }
    }

    /**
     * OliviaDB/oliviadb#577 on a live server: {@code from(position)} starts the stream AFTER the change at that
     * position (spec native-protocol.md 4, "Starting a change stream": STARTED carries "the position the stream
     * starts after"), so a consumer that stores the position of the last change it handled and resumes from it
     * sees every change once, over the native protocol and over HTTP.
     */
    @Test
    void fromAPositionStartsAfterTheChangeAtThatPosition() throws Exception {
        try (Spawned s = new Spawned(null)) {
            Db db = new Db(s.http(Duration.ofSeconds(5)));
            String t = tag();
            Shelves coll = new Shelves(Path.root("Shelf"));
            db.insertMany(
                    coll,
                    List.of(
                            new NewShelf(t + "a", "A", 1),
                            new NewShelf(t + "b", "B", 2),
                            new NewShelf(t + "c", "C", 3)),
                    1,
                    1);
            try (NativeClient c = s.nativeClient()) {
                List<String> positions = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                try (var all = c.changes(List.of("Shelf/*"), "start")) {
                    while (keys.size() < 3 && all.hasNext()) {
                        var j = all.next().toJson();
                        if (j.path("path").asText().contains(t)) {
                            positions.add(j.path("position").asText());
                            keys.add(j.path("path").asText());
                        }
                    }
                }
                assertEquals(3, keys.size(), keys.toString());
                try (var rest = c.changes(List.of("Shelf/*"), positions.get(1))) {
                    assertTrue(rest.hasNext());
                    var first = rest.next().toJson();
                    assertEquals(
                            keys.get(2),
                            first.path("path").asText(),
                            "the change at the position is not delivered again");
                    assertNotEquals(positions.get(1), first.path("position").asText());
                }
            }
        }
    }
}
