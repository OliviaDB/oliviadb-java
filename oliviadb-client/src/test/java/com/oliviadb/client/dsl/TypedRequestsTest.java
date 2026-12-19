// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The typed requests against a stub of the network API that records what it was asked: the default
 * limit of a granted listing (issue 34), the unique lookup's hit (issue 42), references (issue 33),
 * and the runtime interface check of generated code (issue 37).
 */
class TypedRequestsTest {
    private HttpServer server;
    private final AtomicReference<String> asked = new AtomicReference<>();
    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicReference<String> sent = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private Db db(String answer) throws Exception {
        return db(request -> answer);
    }

    private HttpDb db(Function<String, String> answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            asked.set(x.getRequestURI().toString());
            method.set(x.getRequestMethod());
            sent.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = answer.apply(x.getRequestURI().toString()).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new HttpDb(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    /** A listing a profile grants with {@code limit 50}, as generated code writes it. */
    record Limited(Path path) implements CollPath<RowTest.Account, Void>, CanList {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }

        @Override
        public java.util.OptionalInt grantLimit() {
            return java.util.OptionalInt.of(50);
        }
    }

    /** A listing the profile grants without a limit. */
    record Unlimited(Path path) implements CollPath<RowTest.Account, Void>, CanList {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    record NewAccount(String number, long nextSeq) {}

    record Accounts(Path path) implements CollPath<RowTest.Account, NewAccount>, CanInsert, CanPut {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    record AccountPath(Path path) implements NodePath<RowTest.Account>, CanDelete, CanTree {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    record AccountSetPath(Path path) implements NodePath<RowTest.Account>, CanUpdate<Patch>, CanGet {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record NewNoted(String number, long nextSeq, String note) {}

    record Noted(Path path) implements CollPath<RowTest.Account, NewNoted>, CanInsert, CanPut {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    /** Issue 256: a put writes the whole node: an optional field that is null clears it. */
    @Test
    void putSendsNullForAnOptionalFieldThatIsNullButInsertLeavesItOut() throws Exception {
        Db db = db("{\"version\":4,\"results\":[{\"op\":\"update\",\"path\":\"Account/A-1\"}]}");
        Path accounts = Path.root("Account");
        db.put(new AccountSetPath(accounts.level("A-1")), new Noted(accounts), new NewNoted("A-1", 6, null));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var fields = mapper.readTree(sent.get()).path("ops").get(0).path("fields");
        assertTrue(fields.has("note"), fields.toString());
        assertTrue(fields.get("note").isNull(), fields.toString());
        assertEquals(6, fields.path("next_seq").asLong());
        db.put(new AccountSetPath(accounts.level("A-1")), new Noted(accounts), new NewNoted("A-1", 6, "n"));
        assertEquals(
                "n",
                mapper.readTree(sent.get())
                        .path("ops")
                        .get(0)
                        .path("fields")
                        .path("note")
                        .asText());
        // an insert has no field to clear: null is left out
        db.insert(new Noted(accounts), new NewNoted("A-2", 1, null));
        assertFalse(mapper.readTree(sent.get()).path("fields").has("note"));
    }

    /** Issue 115: {@code put} is one transaction with a {@code put} operation, sent once. */
    @Test
    void putSendsOnePutOperationInATransaction() throws Exception {
        Db db = db("{\"version\":4,\"results\":[{\"op\":\"update\",\"path\":\"Account/A-1\"}]}");
        Path accounts = Path.root("Account");
        Written w = db.put(new AccountSetPath(accounts.level("A-1")), new Accounts(accounts), new NewAccount("A-1", 6));
        assertEquals("POST", method.get());
        assertEquals("/v1/txn", asked.get());
        var op = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(sent.get())
                .path("ops")
                .get(0);
        assertEquals("put", op.path("op").asText());
        assertEquals("Account/A-1", op.path("path").asText());
        assertEquals("update", w.results().get(0).op());
        assertEquals("update", w.op());
        assertThrows(
                IllegalArgumentException.class,
                () -> db.put(
                        new AccountSetPath(accounts.level("A-2")), new Accounts(accounts), new NewAccount("A-1", 6)));
    }

    /**
     * Issue 115: {@code put} compiles only on a collection that implements {@code CanPut} (generated
     * where the profile grants the insert and an update of every field a new node sets).
     */
    @Test
    void putDoesNotCompileWithoutTheGrant() throws Exception {
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("put-grant");
        try {
            String body = """
                    package t;
                    import com.oliviadb.client.dsl.*;
                    public class P {
                        record Coll(Path path) implements CollPath<Object, Object>, CanInsert%s {
                            public ModelType<Object> type() { return null; }
                        }
                        record Node(Path path) implements NodePath<Object> {
                            public ModelType<Object> type() { return null; }
                        }
                        static void f(Db db) { db.put(new Node(null), new Coll(null), new Object()); }
                    }
                    """;
            java.util.function.Function<String, Integer> compile = extra -> {
                try {
                    java.nio.file.Path src = dir.resolve("P" + extra.length() + ".java");
                    java.nio.file.Files.createDirectories(dir.resolve("out" + extra.length()));
                    java.nio.file.Files.writeString(
                            src, body.formatted(extra).replace("class P ", "class P" + extra.length() + " "));
                    return compiler.run(
                            null,
                            null,
                            new java.io.ByteArrayOutputStream(),
                            "-d",
                            dir.resolve("out" + extra.length()).toString(),
                            "-cp",
                            System.getProperty("java.class.path"),
                            src.toString());
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            };
            assertEquals(0, compile.apply(", CanPut"), "a collection with CanPut compiles");
            assertEquals(1, compile.apply(""), "without CanPut it does not");
        } finally {
            try (var w = java.nio.file.Files.walk(dir)) {
                w.sorted(java.util.Comparator.reverseOrder())
                        .forEach(f -> f.toFile().delete());
            }
        }
    }

    /** Issue 116: several nodes in one snapshot, a path that fails fails alone. */
    @Test
    void getAllReadsSeveralNodesAndEachFailsAlone() throws Exception {
        Db db = db("""
                {"version":9,"results":[
                 {"path":"Account/A-1","status":200,"node":{"type":"Account","layout":"sha256:a","key":{"number":"A-1"},"fields":{"next_seq":6}}},
                 {"path":"Account/A-2","status":404,"error":{"type":"not-found","title":"no such node","status":404}}]}
                """);
        Path accounts = Path.root("Account");
        Batch<RowTest.Account> b = db.getAll(
                        List.of(new AccountSetPath(accounts.level("A-1")), new AccountSetPath(accounts.level("A-2"))))
                .asOf(9)
                .send();
        assertEquals("POST", method.get());
        assertEquals("/v1/aggregates:batchGet", asked.get());
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(sent.get());
        assertEquals("Account/A-1", body.path("paths").get(0).asText());
        assertEquals("9", body.path("as_of").asText());
        assertEquals(9, b.version());
        assertEquals(2, b.items().size());
        assertEquals("A-1", b.items().get(0).node().number());
        assertTrue(b.items().get(1).error() instanceof com.oliviadb.client.OliviaDbException.NotFoundException);
        assertNull(b.items().get(1).node());
        assertEquals(1, b.found().size());
        asked.set(null);
        assertTrue(db.getAll(List.<AccountSetPath>of()).send().items().isEmpty());
        assertNull(asked.get());
    }

    private static String accountJson(String number, String note) {
        return "{\"type\":\"Account\",\"path\":\"Account/%s\",\"layout\":\"sha256:a\",\"key\":{\"number\":\"%s\"},\"fields\":{\"next_seq\":1%s}}"
                .formatted(number, number, note.isEmpty() ? "" : ",\"note\":\"" + note + "\"");
    }

    /** Issue 116: the targets of a reference field come with the listing, in one batch at its version. */
    @Test
    void includeReadsTheDistinctTargetsInOneBatchAtTheListingsVersion() throws Exception {
        List<String> asked = new CopyOnWriteArrayList<>();
        Db db = db(q -> {
            asked.add(q);
            if (q.contains(":batchGet")) {
                return "{\"version\":7,\"results\":[{\"path\":\"Account/A-9\",\"status\":200,\"node\":"
                        + accountJson("A-9", "")
                        + "},{\"path\":\"Account/A-8\",\"status\":404,\"error\":{\"type\":\"not-found\",\"status\":404}}]}";
            }
            return "{\"nodes\":[" + accountJson("A-1", "A-9") + "," + accountJson("A-2", "A-9") + ","
                    + accountJson("A-3", "") + "," + accountJson("A-4", "A-8") + "],\"version\":7,\"next\":null}";
        });
        Function<RowTest.Account, Ref<RowTest.Account>> field = a -> new Ref<>(a.note() == null ? "" : a.note());
        Function<Ref<RowTest.Account>, AccountSetPath> of =
                r -> new AccountSetPath(Path.root("Account").level(r.text()));
        Included<RowTest.Account, RowTest.Account> got =
                db.list(new Unlimited(Path.root("Account"))).include(field, of).send();
        assertEquals(2, asked.size(), "one listing and one batch, not one read per account: " + asked);
        assertTrue(asked.get(1).contains(":batchGet"), asked.get(1));
        assertEquals(4, got.page().nodes().size());
        assertEquals("A-9", got.get(new Ref<>("A-9")).number());
        assertNull(got.get(new Ref<>("A-8")));
        assertTrue(got.failed().get("A-8") instanceof com.oliviadb.client.OliviaDbException.NotFoundException);
        assertEquals(1, got.targets().size());
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(sent.get());
        assertEquals("7", body.path("as_of").asText(), "the targets are read at the listing's version");
        assertEquals(2, body.path("paths").size(), "the distinct targets only: " + body);
    }

    @Test
    void insertAndDeleteSendWithoutUsingTheirReturnValue() throws Exception {
        Db db = db("{\"version\":3}");
        Path accounts = Path.root("Account");
        db.insert(new Accounts(accounts), new NewAccount("A-1", 6));
        assertEquals("POST", method.get());
        assertEquals("/v1/aggregates/Account/A-1", asked.get());
        db.delete(new AccountPath(accounts.level("A-1")));
        assertEquals("DELETE", method.get());
        assertEquals("/v1/aggregates/Account/A-1", asked.get());
    }

    @Test
    void aListingAsksForTheGrantsLimit() throws Exception {
        Db db = db("{\"nodes\":[],\"version\":3}");
        db.list(new Limited(Path.root("Account"))).send();
        assertTrue(asked.get().contains("limit=50"), asked.get());
        db.list(new Limited(Path.root("Account"))).limit(10).send();
        assertTrue(asked.get().contains("limit=10"), asked.get());
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> db.list(new Limited(Path.root("Account"))).limit(51));
        assertTrue(e.getMessage().contains("at most 50"), e.getMessage());
        db.list(new Unlimited(Path.root("Account"))).send();
        assertFalse(asked.get().contains("limit="), asked.get());
        db.list(new Unlimited(Path.root("Account"))).limit(500).send();
        assertTrue(asked.get().contains("limit=500"), asked.get());
    }

    @Test
    void emptyTransactionsDoNotMakeARequest() throws Exception {
        Db db = db("{\"version\":3}");
        Written result = db.commit(db.begin());
        assertNotNull(result);
        assertEquals(result, db.txn(t -> {}));
        assertEquals(List.of(), result.results());
        assertNull(asked.get());
    }

    /** OliviaDB/oliviadb#107: an operation added after the transaction was sent never reaches the server. */
    @Test
    void aTransactionIsSealedWhenItIsSent() throws Exception {
        Db db = db("{\"version\":4,\"results\":[{\"op\":\"update\",\"path\":\"Account/A-1\"}]}");
        Path accounts = Path.root("Account");
        Txn t = db.begin();
        t.insert(new Accounts(accounts), new NewAccount("A-1", 6));
        db.commit(t);
        assertThrows(IllegalStateException.class, () -> t.insert(new Accounts(accounts), new NewAccount("A-2", 6)));
        assertThrows(IllegalStateException.class, () -> db.commit(t));
        // the function of txn() keeps its Txn after the call: the same error
        Txn[] kept = new Txn[1];
        db.txn(x -> {
            kept[0] = x;
            x.insert(new Accounts(accounts), new NewAccount("A-3", 6));
        });
        assertThrows(
                IllegalStateException.class, () -> kept[0].insert(new Accounts(accounts), new NewAccount("A-4", 6)));
    }

    @Test
    void eachImpliesTree() throws Exception {
        Db db = db(page("A-1", "null", 7));
        assertThrows(
                DecodeException.class,
                () -> db.get(new AccountPath(Path.root("Account").key("A-1")))
                        .each(5)
                        .send());
        assertTrue(asked.get().contains("tree=true"));
        assertTrue(asked.get().contains("each=5"));
    }

    @Test
    void listingRejectsNonpositiveLimit() throws Exception {
        Db db = db(page("A-1", "null", 7));
        assertThrows(
                IllegalArgumentException.class,
                () -> db.listUntyped(Path.root("Account")).limit(0));
        assertNull(asked.get());
    }

    @Test
    void patchCannotSetAndAddTheSameField() {
        Patch p = new Patch() {};
        p.putSet("balance", 20);
        assertThrows(IllegalStateException.class, () -> p.putAdd("balance", 2));
        p.putAdd("count", 2);
        assertThrows(IllegalStateException.class, () -> p.putSet("count", 20));
    }

    @Test
    void multipleObserversReceiveTheSameRequestUntilRemoved() throws Exception {
        Db db = db("{\"nodes\":[],\"version\":3}");
        List<String> operations = new CopyOnWriteArrayList<>();
        RequestObserver a = (op, status, elapsed) -> operations.add("a:" + op);
        RequestObserver b = (op, status, elapsed) -> operations.add("b:" + op);
        db.addObserver(a).addObserver(b).addObserver(a);
        db.listUntyped(Path.root("Account")).send();
        db.removeObserver(a);
        db.listUntyped(Path.root("Account")).send();
        assertEquals(List.of("a:read", "b:read", "b:read"), operations);
    }

    // OliviaDB/oliviadb#111: an instrumentation is told of the start before the request is sent, has
    // its scope open while it is sent (and closed after), and hears how it ended, also a refusal.
    @Test
    void instrumentationStartsBeforeAndEndsAfterTheRequest() throws Exception {
        Db db = db("{\"nodes\":[],\"version\":3}");
        List<String> events = new CopyOnWriteArrayList<>();
        db.instrument(op -> new RequestInstrumentation.Started() {
            {
                events.add("start:" + op);
            }

            @Override
            public RequestInstrumentation.Scope makeCurrent() {
                events.add("open");
                return () -> events.add("close");
            }

            @Override
            public void end(String outcome, Throwable error) {
                events.add("end:" + outcome + ":" + (error == null));
            }
        });
        db.listUntyped(Path.root("Account")).send();
        assertEquals(List.of("start:read", "open", "close", "end:ok:true"), events);
    }

    private static String page(String number, String continuation, long version) {
        return """
                {"nodes":[{"type":"Account","layout":"sha256:a","key":{"number":"%s"},
                "fields":{"next_seq":6}}],"version":%d,"next":%s}
                """.formatted(number, version, continuation);
    }

    @Test
    void listingsFetchLazilyAtTheFirstPagesVersion() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        Db db = db(q -> {
            queries.add(q);
            return q.contains("after=first") ? page("A-2", "null", 7) : page("A-1", "\"first\"", 7);
        });
        var request = db.list(new Limited(Path.root("Account"))).limit(1);
        var all = request.all();
        request.limit(2);
        var nodes = all.iterator();
        assertTrue(queries.isEmpty());
        assertEquals("A-1", nodes.next().number());
        assertEquals(1, queries.size());
        assertFalse(queries.get(0).contains("as_of="));
        assertEquals("A-2", nodes.next().number());
        assertFalse(nodes.hasNext());
        assertEquals(2, queries.size());
        assertTrue(queries.get(1).contains("as_of=7"));
        assertTrue(queries.get(1).contains("after=first"));
        assertTrue(queries.stream().allMatch(q -> q.contains("limit=1")));

        try (var stream = request.stream()) {
            assertEquals(
                    List.of("A-1"), stream.limit(1).map(RowTest.Account::number).toList());
        }
        assertEquals(3, queries.size(), "short-circuiting the stream needs only the first page");
    }

    @Test
    void dbNextReadsThePageAfterAtTheFirstPagesVersion() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        Db db = db(q -> {
            queries.add(q);
            return q.contains("after=first") ? page("A-2", "null", 7) : page("A-1", "\"first\"", 7);
        });
        var first = db.list(new Limited(Path.root("Account"))).limit(1).send();
        assertEquals("A-1", first.nodes().get(0).number());
        var second = db.next(first).orElseThrow();
        assertEquals("A-2", second.nodes().get(0).number());
        assertTrue(
                queries.get(1).contains("after=first")
                        && queries.get(1).contains("as_of=7")
                        && queries.get(1).contains("limit=1"),
                queries.get(1));
        assertTrue(db.next(second).isEmpty(), "after the last page there is none");
        var byHand = new Page<>(List.of(), "x", 1);
        assertThrows(IllegalStateException.class, () -> db.next(byHand));
        assertEquals(
                new Page<>(first.nodes(), first.next(), first.version()), first, "the continuation is not compared");
    }

    @Test
    void anAsyncPageUsesTheSubmittedOptionsAndFetchesAMissingWriterLayout() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        Db db = db(q -> {
            queries.add(q);
            return q.startsWith("/v1/layouts/")
                    ? "{\"fields\":[{\"number\":1,\"name\":\"next_seq\",\"type\":\"int64\"}]}"
                    : page("A-1", "null", 7).replace("sha256:a", "old");
        });
        var request = db.list(new Limited(Path.root("Account"))).limit(2);
        var pending = request.sendAsync();
        request.limit(3);
        var answer = pending.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(6, answer.nodes().get(0).nextSeq());
        assertTrue(queries.get(0).contains("limit=2"));
        assertEquals("/v1/layouts/old", queries.get(1));
    }

    @Test
    void httpPublisherFetchesOnlyOnDemandAndStopsAtTheFirstEmptyBatch() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        HttpDb db = db(q -> {
            queries.add(q);
            return q.contains("from=start") ? """
                    {"position":"p1","changes":[{"type":"Account","op":"delete","position":"p1","version":8}]}
                    """ : "{\"position\":\"p1\",\"changes\":[]}";
        });
        var subscription = new AtomicReference<java.util.concurrent.Flow.Subscription>();
        var item = new java.util.concurrent.CompletableFuture<String>();
        var completed = new java.util.concurrent.CompletableFuture<Void>();
        CanWatch<RowTest.Account> watch = new CanWatch<>() {
            @Override
            public Path path() {
                return Path.root("Account").level("*");
            }

            @Override
            public java.util.Map<String, ModelType<? extends RowTest.Account>> watchTypes() {
                return java.util.Map.of("Account", RowTest.ACCOUNT);
            }
        };
        db.watch(watch).from("start").publisher().subscribe(new java.util.concurrent.Flow.Subscriber<>() {
            @Override
            public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
                subscription.set(s);
            }

            @Override
            public void onNext(Change<RowTest.Account> change) {
                item.complete(change.position());
            }

            @Override
            public void onError(Throwable e) {
                completed.completeExceptionally(e);
            }

            @Override
            public void onComplete() {
                completed.complete(null);
            }
        });
        assertTrue(queries.isEmpty());
        subscription.get().request(1);
        assertEquals("p1", item.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1, queries.size());
        assertTrue(queries.get(0).contains("limit=1"));
        assertFalse(completed.isDone());
        subscription.get().request(1);
        completed.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(2, queries.size());
        assertTrue(queries.get(1).contains("from=p1"));
    }

    @Test
    void aListingWithARepeatedCursorFailsInsteadOfLooping() throws Exception {
        Db db = db(page("A-1", "\"first\"", 7));
        var all = db.list(new Limited(Path.root("Account"))).all().iterator();
        assertEquals("A-1", all.next().number());
        assertTrue(
                assertThrows(DecodeException.class, all::hasNext).getMessage().contains("repeated cursor first"));
    }

    @Test
    void aUniqueLookupGivesThePathOfTheNodeTheIndexFound() throws Exception {
        Db db = db(
                "{\"index\":\"entry_by_ref\",\"results\":[{\"path\":\"Account/A-1/Entry/5\",\"record\":\"Account/A-1\","
                        + "\"root\":{\"type\":\"Account\",\"path\":\"Account/A-1\",\"layout\":\"sha256:a\","
                        + "\"key\":{\"number\":\"A-1\"},\"fields\":{\"next_seq\":6}}}],\"version\":9}");
        Optional<LookupHit<RowTest.Account>> hit =
                db.lookup(Unique.of("entry_by_ref", RowTest.ACCOUNT, "seq-5")).send();
        assertEquals("Account/A-1/Entry/5", hit.orElseThrow().path());
        assertEquals("Account/A-1", hit.get().record());
        assertEquals("A-1", hit.get().root().number());
        Db none = db("{\"index\":\"entry_by_ref\",\"results\":[],\"version\":9}");
        assertTrue(none.lookup(Unique.of("entry_by_ref", RowTest.ACCOUNT, "x"))
                .send()
                .isEmpty());
    }

    /** OliviaDB/oliviadb#306: 150 hits were 100, the server's {@code next} was dropped. */
    @Test
    void aLookupOnAnIndexThatIsNotUniqueFollowsNextToEveryHit() throws Exception {
        java.util.List<String> asks = new java.util.concurrent.CopyOnWriteArrayList<>();
        Function<String, String> pages = uri -> {
            asks.add(uri);
            boolean second = uri.contains("after=k100");
            int from = second ? 100 : 0;
            int n = second ? 50 : 100;
            StringBuilder b = new StringBuilder("{\"index\":\"by_branch\",\"results\":[");
            for (int i = from; i < from + n; i++) {
                b.append(i > from ? "," : "")
                        .append("{\"path\":\"Account/A-")
                        .append(i)
                        .append("\",\"record\":\"Account/A-")
                        .append(i)
                        .append("\"}");
            }
            return b.append("],\"next\":")
                    .append(second ? "null" : "\"k100\"")
                    .append(",\"version\":9}")
                    .toString();
        };
        Db db = db(pages);
        var hits = db.lookup(Many.of("by_branch", RowTest.ACCOUNT, "B1")).send();
        assertEquals(150, hits.size());
        assertEquals("Account/A-149", hits.get(149).path());
        assertEquals(2, asks.size());
        assertFalse(asks.get(0).contains("after="));
        asks.clear();
        assertEquals(
                150,
                db.lookup(Many.of("by_branch", RowTest.ACCOUNT, "B1"))
                        .sendAsync()
                        .get()
                        .size());
    }

    @Test
    void aReferenceIsTheKeyOfItsTarget() {
        NodePath<RowTest.Account> c1 = new NodePath<>() {
            @Override
            public Path path() {
                return Path.root("Customer").level("C1");
            }

            @Override
            public ModelType<RowTest.Account> type() {
                return RowTest.ACCOUNT;
            }
        };
        assertEquals("C1", Ref.to(c1).text());
        NodePath<RowTest.Account> note = new NodePath<>() {
            @Override
            public Path path() {
                return Path.root("Customer").level("C1").child("Note").level("~02");
            }

            @Override
            public ModelType<RowTest.Account> type() {
                return RowTest.ACCOUNT;
            }
        };
        assertEquals("C1/~02", Ref.to(note).text());
        assertTrue(new Ref<>("").text().isEmpty());
    }

    // OliviaDB/oliviadb#344: the decoded key parts, in order across the levels.
    @Test
    void aRefGivesItsDecodedKeyParts() {
        assertEquals(java.util.List.of("S 1"), new Ref<>("S%201").keyParts());
        assertEquals(java.util.List.of("C1", "N/2"), new Ref<>("C1/N%2F2").keyParts());
        assertEquals(java.util.List.of("a", "b,c"), new Ref<>("a,b%2Cc").keyParts());
        assertEquals(java.util.List.of("a+b"), new Ref<>("a%2Bb").keyParts());
        assertTrue(new Ref<>("").keyParts().isEmpty());
        assertEquals(java.util.List.of("C1", "N/2"), new com.oliviadb.client.v2.Ref<>("C1/N%2F2").key());
    }

    // OliviaDB/oliviadb#572: a bad escape is the client's own exception, not URLDecoder's.
    @Test
    void aRefWithABadEscapeIsADecodeException() {
        assertThrows(DecodeException.class, () -> new Ref<>("M%zz").keyParts());
        assertThrows(DecodeException.class, () -> new Ref<>("C1/N%2").keyParts());
        assertThrows(DecodeException.class, () -> new com.oliviadb.client.v2.Ref<>("a%").key());
        assertEquals(java.util.List.of("M 1", "x", "c,1"), new Ref<>("M%201,x/c%2C1").keyParts());
    }

    @Test
    void generatedCodeOfAnotherRuntimeInterfaceFailsWhenItLoads() {
        assertEquals(ModelType.RUNTIME_ABI, ModelType.requireRuntime("0.4.0", ModelType.RUNTIME_ABI));
        IllegalStateException e = assertThrows(
                IllegalStateException.class, () -> ModelType.requireRuntime("0.9.0", ModelType.RUNTIME_ABI + 1));
        assertTrue(e.getMessage().contains("oliviadb 0.9.0"), e.getMessage());
        assertTrue(e.getMessage().contains("interface " + ModelType.RUNTIME_ABI), e.getMessage());
    }

    @Test
    void aTransactionReturnsItsValueAndEveryOperationsPath() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean first = calls.incrementAndGet() == 1;
            byte[] b = (first
                            ? "{\"type\":\"https://olivia-db.com/problems/precondition-failed\",\"detail\":\"changed\"}"
                            : "{\"version\":12,\"results\":[{\"op\":\"insert\",\"path\":\"Customer/C1/Note/~02\"},"
                                    + "{\"op\":\"update\",\"path\":\"Customer/C1\"}]}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(first ? 412 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Db db = new Db(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        Written.Done<String> done = db.txnValueAsync(t -> {
                    int run = runs.incrementAndGet();
                    // A version read afresh by each run (the same request again is not sent, #262).
                    t.unchangedSince(new AccountPath(Path.root("Account").key("A-1")), 9 + run);
                    return "run " + run;
                })
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals("run 2", done.value(), "the value of the run that was sent");
        assertEquals(12, done.written().version());
        assertEquals(2, done.written().results().size());
        assertEquals("02", done.written().results().get(0).ordinal());
        assertEquals("Customer/C1/Note/~02", done.written().results().get(0).path());
        assertNull(done.written().results().get(1).ordinal());
        assertEquals("update", done.written().results().get(1).op());
    }

    @Test
    void aCommittedTransactionWhoseResultsWereLeftOutSaysSoAndIsNotSentAgain() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            // spec native-protocol.md 4: 200 with results [] and results_omitted true.
            byte[] b = "{\"version\":21,\"results\":[],\"results_omitted\":true}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Db db = new Db(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
        Written w = db.txn(t -> t.ops.add(Conn.object().put("op", "noop")));
        assertEquals(1, calls.get(), "a committed write is not sent again");
        assertEquals(21, w.version());
        assertTrue(w.resultsOmitted());
        IllegalStateException e = assertThrows(IllegalStateException.class, w::results);
        assertTrue(e.getMessage().contains("results_omitted"), e.getMessage());
    }
}
