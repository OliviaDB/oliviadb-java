// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.v2.CanDelete;
import com.oliviadb.client.v2.CanInsert;
import com.oliviadb.client.v2.CanUpdate;
import com.oliviadb.client.v2.Condition;
import com.oliviadb.client.v2.Fields;
import com.oliviadb.client.v2.Guards;
import com.oliviadb.client.v2.Idempotency;
import com.oliviadb.client.v2.Keys;
import com.oliviadb.client.v2.Version;
import com.oliviadb.client.v2.Written;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The version 2 handle against a server this test starts ({@code OLIVIADB_SERVER_BIN}); skipped without it. Every
 * SDK runs the same scenarios against the same schema ({@code v2/v2.olv}). Expected answers are those of spec
 * {@code native-protocol.md} 4.10 and 4.11.
 */
class V2LiveTest {
    @TempDir
    Path dir;

    private Process server;
    private ProcessBuilder launch;
    private int port;
    private int nativePort;
    private OliviaDbClient client;
    private V2Db db;

    @BeforeEach
    void start() throws Exception {
        String bin = System.getenv("OLIVIADB_SERVER_BIN");
        assumeTrue(bin != null && !bin.isEmpty(), "OLIVIADB_SERVER_BIN is not set");
        try (var in = V2LiveTest.class.getResourceAsStream("/v2/v2.olv")) {
            Files.write(dir.resolve("v2.olv"), in.readAllBytes());
        }
        try (var s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        try (var s = new ServerSocket(0)) {
            nativePort = s.getLocalPort();
        }
        var config = new ObjectMapper().createObjectNode();
        config.put("listen", "127.0.0.1:" + port).put("dir", "data").put("schema", "v2.olv");
        config.put("native_listen", "127.0.0.1:" + nativePort);
        // A stream paused for half a second is ended (stream-paused), so a scenario meets it.
        config.putObject("native_limits").put("credit_timeout_ms", 500);
        var key = config.putArray("api_keys").addObject();
        // SHA-256 of "sdk-key"
        key.put("sha256", "cc677751b8441e282621773a9be4622b11cd5bcffce54caabdd19f60e07d556c")
                .put("tenant", "sdk")
                .put("principal", "sdk-agent")
                .putArray("scopes")
                .add("read")
                .add("write");
        Files.writeString(dir.resolve("config.json"), config.toString());
        launch = new ProcessBuilder(bin, "--config", "config.json")
                .directory(dir.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        serve();
        client = OliviaDbClient.builder(URI.create("http://127.0.0.1:" + port))
                .apiKey("sdk-key")
                .build();
        db = new V2Db(client);
    }

    private void serve() throws Exception {
        server = launch.start();
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (true) {
            try (var s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", port), 1000);
                return;
            } catch (java.io.IOException e) {
                assertTrue(System.nanoTime() < deadline, "the server did not listen");
                Thread.sleep(50);
            }
        }
    }

    @AfterEach
    void stop() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.destroy();
            server.waitFor();
        }
    }

    record Shelf(String id) implements CanInsert, CanUpdate, CanDelete {
        @Override
        public String tpath() {
            return "Shelf";
        }

        @Override
        public ObjectNode toWire() {
            return JsonNodeFactory.instance.objectNode().put("id", id);
        }
    }

    record Draft(String label, Integer count, String opened) implements Fields {
        @Override
        public ObjectNode toFields() {
            var m = JsonNodeFactory.instance.objectNode();
            if (label != null) {
                m.put("label", label);
            }
            if (count != null) {
                m.put("count", count);
            }
            if (opened != null) {
                m.put("opened", opened);
            }
            return m;
        }
    }

    record Node(String label, int count) {
        static Node fromWire(JsonNode n) {
            return new Node(
                    n.path("fields").path("label").asText(),
                    n.path("fields").path("count").asInt());
        }
    }

    record Mark(String id) implements CanInsert {
        @Override
        public String tpath() {
            return "Shelf/Mark";
        }

        @Override
        public ObjectNode toWire() {
            return JsonNodeFactory.instance.objectNode().put("id", id);
        }
    }

    /** Spec sdk-dsl.md 3: a child added after {@code read} does not refuse the commit; the aggregate guard does. */
    @Test
    void readGuardsTheNodeAndNotWhatIsUnderIt() {
        var k = new Shelf("s9");
        db.insert(new Draft("a", 1, null), Keys.of(k));
        java.util.function.Consumer<String> under =
                id -> db.insert(new Draft("m", null, null), Keys.of(k, new Mark(id)));

        db.transaction(t -> {
            t.read(Node::fromWire, k);
            under.accept("m1");
        });

        assertThrows(
                OliviaDbException.StaleRecordException.class,
                () -> db.transaction(t -> {
                    var v = t.peek(Node::fromWire, k);
                    t.unchangedSinceAggregate(v.version(), k);
                    under.accept("m2");
                }));
    }

    private static Condition condition(String name, String json) throws Exception {
        return new Condition(name, (ObjectNode) new ObjectMapper().readTree(json));
    }

    /** Scenario "conditions" (OliviaDB/oliviadb#321). */
    @Test
    void aRefusedConditionIsTheConditionThatWasGiven() throws Exception {
        var k = new Shelf("s1");
        Version first = db.insert(new Draft("a", 1, null), Keys.of(k)).version();

        Condition open = condition("open", "{\"label\":\"zzz\"}");
        Condition other = condition("other", "{\"label\":\"a\"}");
        var e = assertThrows(
                OliviaDbException.ConditionFailedException.class,
                () -> db.update(
                        new Draft(null, 2, null),
                        Keys.of(k),
                        Guards.none().where(other).where(open)));
        assertTrue(e.failed(open));
        assertFalse(e.failed(other));
        assertEquals(java.util.Optional.of("open"), e.conditionName());
        assertEquals(java.util.Optional.of("where"), e.phase());

        // a condition with no name is found the same way; `after` is checked on the written values
        Condition small = condition(null, "{\"count\":{\"le\":5}}");
        e = assertThrows(
                OliviaDbException.ConditionFailedException.class,
                () -> db.update(
                        new Draft(null, 9, null), Keys.of(k), Guards.none().after(small)));
        assertTrue(e.failed(small));
        assertEquals(java.util.Optional.of("after"), e.phase());
        assertEquals(new Node("a", 1), db.get(Node::fromWire, k), "a refused write changes nothing");

        // ifVersion: the node changed since `first`
        db.update(new Draft(null, 2, null), Keys.of(k), Guards.none());
        assertThrows(
                OliviaDbException.StaleRecordException.class,
                () -> db.update(
                        new Draft(null, 3, null), Keys.of(k), Guards.none().ifVersion(first)));
    }

    enum Op {
        POST
    }

    /** A one-node write under a key, over the native protocol (parameter {@code idempotency-key}). */
    @Test
    void overTheNativeProtocolTheServerAppliesAKeyedDeleteOnce() {
        db.insert(new Draft("x", 1, null), Keys.of(new Shelf("kw")));
        try (var n = com.oliviadb.client.NativeClient.connectTcp("127.0.0.1", nativePort, "token", "sdk-key")) {
            var typed = new Db(n);
            var shelf = new KeyedWritesTest.ShelfPath(
                    com.oliviadb.client.dsl.Path.root("Shelf").key("kw"));
            com.oliviadb.client.dsl.Written first = typed.idempotent("del-kw").delete(shelf);
            assertEquals(Boolean.FALSE, first.replayed());
            com.oliviadb.client.dsl.Written again = typed.idempotent("del-kw").delete(shelf);
            assertEquals(Boolean.TRUE, again.replayed());
            assertEquals(first.version(), again.version());
        }
    }

    /** Scenario "keys" (OliviaDB/oliviadb#322). */
    @Test
    void aRepeatedKeyAnswersTheStoredResult() {
        String key = Idempotency.key(Op.POST, "r1");
        assertEquals("post:r1", key);
        java.util.function.Function<String, Written> send = label -> db.transaction(t -> {
            t.insert(new Draft(label, 1, null), Keys.of(new Shelf("s2")));
            t.idempotencyKey(key);
        });
        Written a = send.apply("a");
        assertEquals(Boolean.FALSE, a.replayed());
        Written b = send.apply("a");
        assertEquals(Boolean.TRUE, b.replayed());
        assertEquals(a.version(), b.version());
        assertThrows(OliviaDbException.IdempotencyConflictException.class, () -> send.apply("b"));
    }

    /** Scenario "as_of" (OliviaDB/oliviadb#325; spec native-protocol.md 4.10). */
    @Test
    void aReadAsOfAVersionOrAMomentShowsTheStateThen() throws Exception {
        var k = new Shelf("s3");
        Version v1 = db.insert(new Draft("a", 1, null), Keys.of(k)).version();
        // a moment after the first commit and before the second: the server's clock is this machine's
        Thread.sleep(20);
        Instant between = Instant.now();
        Thread.sleep(20);
        db.update(new Draft(null, 2, null), Keys.of(k), Guards.none());
        assertEquals(1, db.getAsOf(Node::fromWire, v1, k).count());
        assertEquals(1, db.getAsOf(Node::fromWire, between, k).count());
        assertEquals(2, db.getAsOf(Node::fromWire, Instant.now(), k).count(), "as of now: the newest");
        assertEquals(2, db.get(Node::fromWire, k).count());
    }

    static final ModelType<Object> SHELF = ModelType.<Object>of("Shelf", "sha256:00")
            .key("id", FieldType.string(16))
            .field(1, "label", FieldType.string(40))
            .field(2, "count", FieldType.INT32)
            .build(r -> r);

    record Shelves(com.oliviadb.client.dsl.Path path) implements CollPath<Object, Object>, CanList {
        @Override
        public ModelType<Object> type() {
            return SHELF;
        }
    }

    static final class CountRange extends Where {
        CountRange count(Order o, int v) {
            compare("count", o, v);
            return this;
        }
    }

    private static <S> List<String> show(List<Group<S>> groups, String key) {
        return groups.stream()
                .map(g -> g.key().get(key).asText() + " " + g.count() + " " + g.sum())
                .toList();
    }

    /** Scenario "group_by" (OliviaDB/oliviadb#324; spec native-protocol.md 4.6 and 4.7). */
    @Test
    void aListingIsGroupedByFieldsAndDatesInOneWalk() {
        String[][] rows = {
            {"g1", "a", "1", "2026-01-10"},
            {"g2", "a", "2", "2026-01-20"},
            {"g3", "b", "4", "2026-02-01"},
            {"g4", "b", "8", "2026-03-01"}
        };
        for (String[] r : rows) {
            db.insert(new Draft(r[1], Integer.valueOf(r[2]), r[3]), Keys.of(new Shelf(r[0])));
        }
        var count = new IntegerField<Object, Integer>("count", FieldType.INT32);
        var opened = new OrderedField<Object, String>("opened", FieldType.string(10));
        var typed = new Db(client);
        var all = new Shelves(com.oliviadb.client.dsl.Path.root("Shelf"));
        var byLabel = List.of("a 2 3", "b 2 12");
        assertEquals(byLabel, show(typed.list(all).groupSum(count, "label"), "label"));
        // a page of one node: the groups of the pages are merged
        assertEquals(byLabel, show(typed.list(all).limit(1).groupSum(count, "label"), "label"));
        assertEquals(
                List.of("2026-01-01 2 3", "2026-02-01 1 4", "2026-03-01 1 8"),
                show(typed.list(all).groupSum(count, Group.month(opened)), "month(opened)"));
        // two comparisons of one field are a range: 2 <= count < 8
        var range = new CountRange().count(Where.Order.GE, 2).count(Where.Order.LT, 8);
        assertEquals(
                List.of("a 1 2", "b 1 4"), show(typed.list(all).where(range).groupSum(count, "label"), "label"));
    }

    record Nick(String nick) implements Fields {
        @Override
        public ObjectNode toFields() {
            return JsonNodeFactory.instance
                    .objectNode()
                    .put("label", "l")
                    .put("count", 1)
                    .put("nick", nick);
        }
    }

    /**
     * Scenario "chars" (OliviaDB/oliviadb#647; spec schema.md 4.17): the server takes and refuses the texts that the
     * client's own check takes and refuses (CharsLimitTest).
     */
    @Test
    void theServerCountsACharsLimitInCodePoints() {
        String smile = "\uD83D\uDE00";
        String e = "e\u0301";
        String thumb = "\uD83D\uDC4D\uD83C\uDFFD";
        int i = 0;
        for (String ok : List.of(smile.repeat(4), e + e, thumb + thumb, "abcd")) {
            db.insert(new Nick(ok), Keys.of(new Shelf("n" + i++)));
        }
        for (String bad : List.of(smile.repeat(5), e + e + "e", "abcde")) {
            var x = assertThrows(
                    OliviaDbException.InvalidRequestException.class,
                    () -> db.insert(new Nick(bad), Keys.of(new Shelf("no"))),
                    bad);
            assertEquals("nick", x.field().orElseThrow());
        }
    }

    private static String label(JsonNode n) {
        return n.path("fields").path("label").asText();
    }

    /**
     * Scenario "reads": batch get, lookup, text search, vector search and the single writes (spec native-protocol.md
     * 4, 4.1; the operations of the network API the handle serves).
     */
    @Test
    void theHandleReadsByBatchIndexAndSearchAndWritesOneNode() throws Exception {
        String[] labels = {"red apple", "green pear", "red pear"};
        for (int i = 0; i < labels.length; i++) {
            db.insert(new Draft(labels[i], i + 1, null), Keys.of(new Shelf("r" + (i + 1))));
        }
        db.update(new Draft(null, 9, null), Keys.of(new Shelf("r1")), Guards.none());

        var batch = db.getMany(
                Node::fromWire,
                List.of(List.of(new Shelf("r1")), List.of(new Shelf("none")), List.of(new Shelf("r2"))));
        assertEquals(new Node("red apple", 9), batch.items().get(0).value());
        assertEquals(404, batch.items().get(1).error().status());
        assertEquals("Shelf/r2", batch.items().get(2).path());

        var hits = db.lookup(V2LiveTest::label, "shelf_by_label", "red pear");
        assertEquals(1, hits.size());
        assertEquals("Shelf/r3", hits.get(0).path());
        assertEquals("red pear", hits.get(0).root());

        var found = db.search(V2LiveTest::label, "Shelf", "apple", 5, null);
        assertEquals(List.of("red apple"), found.stream().map(h -> h.value()).toList());

        // a vector index follows the writes: ask until it has applied them
        List<V2Db.Scored<String>> nearest = List.of();
        for (int i = 0; i < 200 && nearest.isEmpty(); i++) {
            Thread.sleep(50);
            try {
                nearest = db.vectorSearch(V2LiveTest::label, "shelf_text", "green pear", 1);
            } catch (OliviaDbException e) {
                // not built yet
            }
        }
        assertEquals("green pear", nearest.get(0).value());

        db.delete(Keys.of(new Shelf("r1")), Guards.none());
        var gone = assertThrows(OliviaDbException.class, () -> db.get(Node::fromWire, new Shelf("r1")));
        assertEquals(404, gone.status());
    }

    // ---- change streams (spec sdk-dsl.md 8; OliviaDB/oliviadb#333, #354). Every SDK runs these. ----

    static final CanWatch<Object> ALL_SHELVES = new CanWatch<>() {
        @Override
        public com.oliviadb.client.dsl.Path path() {
            return com.oliviadb.client.dsl.Path.root("Shelf");
        }

        @Override
        public java.util.Map<String, ModelType<? extends Object>> watchTypes() {
            return java.util.Map.of("Shelf", SHELF);
        }
    };

    private static List<String> paths(int a, int b) {
        return java.util.stream.IntStream.range(a, b)
                .mapToObj(i -> "Shelf/c%03d".formatted(i))
                .toList();
    }

    private static List<String> take(Db.ChangeStream<Object> stream, int n, long pauseMs) throws Exception {
        var out = new java.util.ArrayList<String>();
        for (int i = 0; i < n; i++) {
            Thread.sleep(pauseMs);
            out.add(stream.next().path());
        }
        return out;
    }

    private void put(int i) {
        db.insert(new Draft("x", i, null), Keys.of(new Shelf("c%03d".formatted(i))));
    }

    private void scenario(V2Db streams) throws Exception {
        java.util.function.Function<String, Db.ChangeStream<Object>> open = from ->
                streams.changes(ALL_SHELVES).from(from).buffer(4).poll(java.time.Duration.ofMillis(20)).stream();
        // A write made after the call returned is on the stream; a slow reader gets each once, in order.
        var stream = open.apply("now");
        for (int i = 0; i < 30; i++) {
            put(i);
        }
        assertEquals(paths(0, 10), take(stream, 10, 3));
        String at = stream.position().orElseThrow();
        stream.close();
        stream = open.apply(at);
        assertEquals(paths(10, 30), take(stream, 20, 0));
        // Longer than credit_timeout_ms (500 ms) without taking: resumed by the SDK.
        for (int i = 30; i < 40; i++) {
            put(i);
        }
        assertEquals(paths(30, 31), take(stream, 1, 0));
        Thread.sleep(1500);
        assertEquals(paths(31, 40), take(stream, 9, 0));
        // The server is restarted under the stream.
        server.destroyForcibly().waitFor();
        serve();
        for (int i = 40; i < 45; i++) {
            put(i);
        }
        assertEquals(paths(40, 45), take(stream, 5, 0));
        stream.close();
        // More opened and closed than a principal may hold open (8).
        for (int i = 0; i < 20; i++) {
            open.apply("now").close();
        }
        // close ends a hasNext that waits.
        var waiting = streams.changes(ALL_SHELVES).poll(java.time.Duration.ofSeconds(30)).stream();
        var closer = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            waiting.close();
        });
        closer.start();
        assertFalse(waiting.hasNext());
        closer.join();
    }

    @Test
    void aChangeStreamOverHttpLosesNothing() throws Exception {
        scenario(db);
    }

    @Test
    void aChangeStreamOverTheNativeProtocolLosesNothing() throws Exception {
        try (var pool = com.oliviadb.client.NativePool.tcp(List.of("127.0.0.1:" + nativePort), "token", "sdk-key", 1)) {
            scenario(new V2Db(pool));
        }
    }

    /** The asynchronous form: the publisher is the same stream, so it resumes too. */
    private void published(V2Db streams) throws Exception {
        var got = new java.util.concurrent.LinkedBlockingQueue<Object>();
        var subscription = new java.util.concurrent.CompletableFuture<java.util.concurrent.Flow.Subscription>();
        streams.changes(ALL_SHELVES).from("start").publisher(4).subscribe(new java.util.concurrent.Flow.Subscriber<>() {
            @Override
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
                subscription.complete(s);
            }

            @Override
            public void onNext(Change<Object> change) {
                got.add(change.path());
            }

            @Override
            public void onError(Throwable e) {
                got.add(e);
            }

            @Override
            public void onComplete() {
                got.add("complete");
            }
        });
        var s = subscription.get();
        for (int i = 0; i < 10; i++) {
            put(i);
        }
        s.request(10);
        for (String path : paths(0, 10)) {
            assertEquals(path, got.poll(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        // Nothing is delivered that was not asked for.
        put(10);
        assertEquals(null, got.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS));
        server.destroyForcibly().waitFor();
        serve();
        put(11);
        s.request(2);
        for (String path : paths(10, 12)) {
            assertEquals(path, got.poll(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        s.cancel();
    }

    @Test
    void aPublisherOverHttpResumes() throws Exception {
        published(db);
    }

    @Test
    void aPublisherOverTheNativeProtocolResumes() throws Exception {
        try (var pool = com.oliviadb.client.NativePool.tcp(List.of("127.0.0.1:" + nativePort), "token", "sdk-key", 1)) {
            published(new V2Db(pool));
        }
    }
}
