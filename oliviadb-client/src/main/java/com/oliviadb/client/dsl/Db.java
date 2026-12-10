// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * A typed database over HTTP ({@link OliviaDbClient}) or the native protocol ({@link NativeClient});
 * the generated {@code <Schema>Db} is one. Requests are built and end with {@code send()}.
 *
 * <p><b>Threads.</b> A {@code Db} is thread-safe: create one per process over a shared client and
 * use it from every thread. The request builders it returns ({@code get}, {@code list}, ...) and
 * the {@link Txn} that {@link #txn}'s function receives belong to the calling thread: a
 * transaction is collected by one function call and sent as one request, so there is no
 * transaction bound to a thread and no transaction object to share ({@link #begin} and {@link
 * #commit} let a framework bind one). Its lifecycle is its
 * client's: close the {@link NativeClient} when the application stops.
 */
public class Db {
    /** How often {@link #txn} runs its function again after a 412. */
    public static final int TXN_RETRIES = 3;

    private final Conn conn;

    public Db(OliviaDbClient client) {
        this.conn = new Conn(client);
    }

    /**
     * A typed client over a native connection ({@link NativeClient}) or a {@link
     * com.oliviadb.client.NativePool} that connects again after a restart.
     */
    public Db(com.oliviadb.client.NativeTransport client) {
        this.conn = new Conn(client);
    }

    /** What the watch of {@link HttpDb} and {@link NativeDb} sends through. */
    final Conn conn() {
        return conn;
    }

    /** Read a node with its subtree when asked ({@code tree()}). */
    public <M, P extends CanTree & NodePath<M>> TreeGet<M> get(P p) {
        return new TreeGet<>(conn, p);
    }

    /** Read a node. */
    public <M, P extends CanGet & NodePath<M>> Get<M> get(P p) {
        return new Get<>(conn, p);
    }

    /** A page of a listing. */
    public <M, C extends CanList & CollPath<M, ?>> ListReq<M> list(C c) {
        return new ListReq<>(conn, c.path(), n -> c.type().decode(n, conn::layoutFields), c.grantLimit());
    }

    /**
     * The node an index with {@code unique} finds, or empty: its path (for an index on a child type,
     * which child), its record's path and the record's root. The root is null when the profile does
     * not show it, as with {@link #lookup(Many)}.
     */
    public <R> Request<Optional<LookupHit<R>>> lookup(Unique<R> k) {
        return () -> {
            List<Conn.Hit> hits = conn.lookup(k.index(), k.key());
            if (hits.isEmpty()) {
                return Optional.empty();
            }
            Conn.Hit h = hits.get(0);
            return Optional.of(new LookupHit<>(
                    h.path(), h.record(), h.root() == null ? null : k.root().decode(h.root(), conn::layoutFields)));
        };
    }

    /** Every node an index that is not unique finds. */
    public <R> Request<List<LookupHit<R>>> lookup(Many<R> k) {
        return () -> {
            List<LookupHit<R>> out = new ArrayList<>();
            for (Conn.Hit h : conn.lookup(k.index(), k.key())) {
                out.add(new LookupHit<>(
                        h.path(), h.record(), h.root() == null ? null : k.root().decode(h.root(), conn::layoutFields)));
            }
            return out;
        };
    }

    /** Ranked text search over an aggregate. */
    public <H> SearchReq<H> search(Searchable<H> s, String text) {
        return new SearchReq<>(conn, s, text);
    }

    public <M, N, C extends CanInsert & CollPath<M, N>> Insert insert(C c, N n) {
        return new Insert(conn, c, n);
    }

    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written updateWith(P p, X patch) {
        return written(conn.write("PATCH", p.path(), patch.body(p.type())));
    }

    /** {@code update(path, a -> a.setStatus(..).addBalance(..))}: the patch from an empty one. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written update(P p, UnaryOperator<X> f) {
        return updateWith(p, f.apply(p.patch()));
    }

    public <M, P extends CanDelete & NodePath<M>> Delete delete(P p) {
        return new Delete(conn, p.path());
    }

    /** A node of any type, by an untyped path. */
    public UntypedGet getUntyped(Path p) {
        return new UntypedGet(conn, p);
    }

    /** A page of a listing, by an untyped path. */
    public ListReq<Node> listUntyped(Path p) {
        return new ListReq<>(conn, p, Node::of, null);
    }

    /**
     * Operations as one transaction, all or none: {@code f} collects them (reads in it are sent at
     * once), then they are sent as one {@code POST /v1/txn}. An answer 412 (a precondition of
     * {@code unchangedSince} or {@code updateChecked} failed) runs {@code f} again, at most {@link
     * #TXN_RETRIES} times.
     */
    /**
     * A transaction whose operations the caller collects over several calls (a framework's
     * transaction bound to a thread, such as Spring's) and sends with {@link #commit}: the same
     * operations and request as {@link #txn}, without running anything again after a 412.
     * Not thread-safe: use it from one thread, and commit it or drop it.
     */
    public Txn begin() {
        return new Txn(this);
    }

    /**
     * Send the operations of a transaction from {@link #begin} as one request ({@code POST
     * /v1/txn}); nothing when it has none. A failed precondition is the {@link OliviaDbException}
     * with status 412: the transaction did nothing, and the caller decides whether to run its work
     * again.
     */
    public Written commit(Txn t) {
        if (t.ops.isEmpty()) {
            return null;
        }
        ObjectNode body = Conn.object();
        ArrayNode ops = body.putArray("ops");
        t.ops.forEach(ops::add);
        return written(conn.txn(body));
    }

    /** Tell {@code o} of every request this {@code Db} makes from now on (null: none). */
    public Db observe(RequestObserver o) {
        conn.observer = o;
        return this;
    }

    public Written txn(Consumer<Txn> f) {
        return txnValue(t -> {
                    f.accept(t);
                    return null;
                })
                .written();
    }

    /**
     * Like {@link #txn}, for a function that computes something while it collects (the key it
     * chose, a value it read): the value of the run that was sent comes back with the answer, so
     * that nothing needs to leave the function through a captured holder. The answer's {@link
     * Written#results} has the path (and a twin's ordinal) of every operation.
     */
    public <T> Written.Done<T> txnValue(java.util.function.Function<Txn, T> f) {
        OliviaDbException last = null;
        for (int i = 0; i <= TXN_RETRIES; i++) {
            Txn t = new Txn(this);
            T value = f.apply(t);
            ObjectNode body = Conn.object();
            ArrayNode ops = body.putArray("ops");
            t.ops.forEach(ops::add);
            try {
                return new Written.Done<>(value, written(conn.txn(body)));
            } catch (OliviaDbException e) {
                if (e.status() != 412) {
                    throw e;
                }
                last = e;
            }
        }
        throw last;
    }

    <M> Versioned<M> readOne(NodePath<M> p, Map<String, String> params) {
        JsonNode v = conn.read(p.path(), params, false);
        return new Versioned<>(p.type().decode(v, conn::layoutFields), version(v));
    }

    static long version(JsonNode v) {
        JsonNode x = v.get("version");
        if (x == null || !(x.isIntegralNumber() || x.isTextual())) {
            throw new DecodeException("version: " + x);
        }
        return x.isTextual() ? Long.parseUnsignedLong(x.textValue()) : x.longValue();
    }

    static Written written(JsonNode v) {
        JsonNode p = v.get("path");
        List<Written.Result> results = new ArrayList<>();
        for (JsonNode r : v.path("results")) {
            results.add(new Written.Result(
                    r.path("op").asText(""),
                    r.hasNonNull("path") ? r.path("path").asText() : null,
                    r));
        }
        return new Written(version(v), p != null && p.isTextual() ? p.textValue() : null, List.copyOf(results));
    }

    /** An insert's path (the collection's, with the new node's level) and body. */
    record InsertOp(Path path, ObjectNode body) {}

    static InsertOp insertOp(CollPath<?, ?> c, Object n, Position position) {
        ModelType<?> t = c.type();
        // The level is the key parts in their declared order (spec/path-keys.md, "Composite
        // keys"). The key table is a map whose iteration order is unspecified (generated code
        // gives Map.ofEntries, whose order changes from one JVM run to the next), so the order
        // is the new node's: generated code declares its key parts first, in the schema's order.
        List<Object> parts = new ArrayList<>();
        for (var rc : n.getClass().getRecordComponents()) {
            if (t.key().containsKey(rc.getName())) {
                parts.add(ModelType.component(n, rc.getName()));
            }
        }
        if (parts.size() != t.key().size()) {
            throw new IllegalArgumentException(n.getClass().getName() + " does not give every key part of " + t.tpath()
                    + ": " + t.key().keySet());
        }
        String level = parts.isEmpty() ? null : Path.levelOf(parts.toArray());
        Map<String, Object> rest = new LinkedHashMap<>();
        for (var rc : n.getClass().getRecordComponents()) {
            if (!t.key().containsKey(rc.getName())) {
                rest.put(rc.getName(), ModelType.component(n, rc.getName()));
            }
        }
        ObjectNode body = Conn.object();
        body.set("fields", ModelType.encode(t.decl(), rest, Conn.object()));
        JsonNode pos = position == null ? null : position.json(level);
        if (pos != null) {
            body.set("position", pos);
        }
        return new InsertOp(level == null ? c.path() : c.path().level(level), body);
    }

    /**
     * A request ready to send.
     *
     * @param <T> its answer
     */
    @FunctionalInterface
    public interface Request<T> {
        T send();
    }

    /** A node read. */
    public static class Get<M> implements Request<M> {
        final Conn conn;
        final NodePath<M> p;
        final Map<String, String> params = new LinkedHashMap<>();

        Get(Conn conn, NodePath<M> p) {
            this.conn = conn;
            this.p = p;
        }

        /** At a version. */
        public Get<M> asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        @Override
        public M send() {
            return sendVersioned().model();
        }

        /** The model and the version it was read at. */
        public Versioned<M> sendVersioned() {
            JsonNode v = conn.read(p.path(), params, false);
            return new Versioned<>(p.type().decode(v, conn::layoutFields), version(v));
        }
    }

    /** A node read the profile lets read with its subtree. */
    public static final class TreeGet<M> extends Get<M> {
        TreeGet(Conn conn, NodePath<M> p) {
            super(conn, p);
        }

        /** With the node's subtree (each listing the profile grants). */
        public TreeGet<M> tree() {
            params.put("tree", "true");
            return this;
        }

        /** At most {@code n} children of every listing in the subtree. */
        public TreeGet<M> each(int n) {
            params.put("each", Integer.toString(n));
            return this;
        }

        @Override
        public TreeGet<M> asOf(long v) {
            super.asOf(v);
            return this;
        }
    }

    /** A listing. */
    public static final class ListReq<M> implements Request<Page<M>> {
        private final Conn conn;
        private final Path path;
        private final java.util.function.Function<JsonNode, M> decode;
        private final Map<String, String> params = new LinkedHashMap<>();

        private final Integer grant;

        ListReq(Conn conn, Path path, java.util.function.Function<JsonNode, M> decode, Integer grant) {
            this.conn = conn;
            this.path = path;
            this.decode = decode;
            this.grant = grant;
            if (grant != null) {
                params.put("limit", Integer.toString(grant));
            }
        }

        /** After the key with these first parts. */
        public ListReq<M> after(Object... parts) {
            params.put("after", Path.levelOf(parts));
            return this;
        }

        /** After a page's {@code next}, as given. */
        public ListReq<M> afterNext(String next) {
            params.put("after", next);
            return this;
        }

        public ListReq<M> to(Object... parts) {
            params.put("to", Path.levelOf(parts));
            return this;
        }

        public ListReq<M> prefix(Object... parts) {
            params.put("prefix", Path.levelOf(parts));
            return this;
        }

        /** At most {@code n} nodes; above the profile's grant it throws {@link IllegalArgumentException} (the server would refuse it). */
        public ListReq<M> limit(int n) {
            if (grant != null && n > grant) {
                throw new IllegalArgumentException(
                        "limit " + n + ": the profile grants at most " + grant + " nodes per call of this listing");
            }
            params.put("limit", Integer.toString(n));
            return this;
        }

        public ListReq<M> asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        @Override
        public Page<M> send() {
            JsonNode v = conn.read(path, params, true);
            List<M> nodes = new ArrayList<>();
            for (JsonNode n : v.path("nodes")) {
                nodes.add(decode.apply(n));
            }
            JsonNode next = v.get("next");
            return new Page<>(
                    List.copyOf(nodes), next != null && next.isTextual() ? next.textValue() : null, version(v));
        }
    }

    /** A search. */
    public static final class SearchReq<H> implements Request<List<Scored<H>>> {
        private final Conn conn;
        private final Searchable<H> s;
        private final ObjectNode body = Conn.object();

        SearchReq(Conn conn, Searchable<H> s, String text) {
            this.conn = conn;
            this.s = s;
            body.put("query", text);
        }

        public SearchReq<H> budget(long tokens) {
            body.put("budget", tokens);
            return this;
        }

        public SearchReq<H> limit(int n) {
            body.put("limit", n);
            return this;
        }

        @Override
        public List<Scored<H>> send() {
            List<Scored<H>> out = new ArrayList<>();
            for (Map.Entry<JsonNode, Double> e : conn.search(s.aggregate(), body)) {
                String t = e.getKey().path("type").asText("");
                ModelType<? extends H> m = s.hits().get(t);
                if (m == null) {
                    throw new DecodeException("a search hit of type " + t + ", which the generated code does not know");
                }
                out.add(new Scored<>(
                        m.decode(e.getKey(), conn::layoutFields),
                        e.getKey().path("path").asText(""),
                        e.getValue()));
            }
            return out;
        }
    }

    /** An insert. */
    public static final class Insert implements Request<Written> {
        private final Conn conn;
        private final CollPath<?, ?> c;
        private final Object n;
        private Position position;

        Insert(Conn conn, CollPath<?, ?> c, Object n) {
            this.conn = conn;
            this.c = c;
            this.n = n;
        }

        /** Where a new twin goes among the twins with its key. */
        public Insert position(Position p) {
            this.position = p;
            return this;
        }

        @Override
        public Written send() {
            InsertOp op = insertOp(c, n, position);
            return written(conn.write("POST", op.path(), op.body()));
        }
    }

    /** A delete. */
    public static final class Delete implements Request<Written> {
        private final Conn conn;
        private final Path p;
        private boolean ifExists;

        Delete(Conn conn, Path p) {
            this.conn = conn;
            this.p = p;
        }

        /** A missing node deletes nothing instead of answering 404 (in a transaction). */
        public Delete ifExists() {
            this.ifExists = true;
            return this;
        }

        @Override
        public Written send() {
            if (ifExists) {
                ObjectNode body = Conn.object();
                body.putArray("ops")
                        .addObject()
                        .put("op", "delete")
                        .put("path", p.text())
                        .put("if_exists", true);
                return written(conn.txn(body));
            }
            return written(conn.write("DELETE", p, Conn.object()));
        }
    }

    /** The paths' types and texts a watch sends and decodes by. */
    abstract static class Watched<C> {
        final Conn conn;
        final List<CanWatch<C>> paths;
        String from = "now";

        Watched(Conn conn, List<CanWatch<C>> paths) {
            this.conn = conn;
            this.paths = paths;
        }

        Map<String, ModelType<? extends C>> types() {
            Map<String, ModelType<? extends C>> t = new LinkedHashMap<>();
            paths.forEach(p -> t.putAll(p.watchTypes()));
            return t;
        }

        List<String> texts() {
            return paths.stream().map(p -> p.path().text()).toList();
        }
    }

    /**
     * A watch of the change stream over HTTP ({@link HttpDb#watch}): {@link #send} reads one batch.
     * The native protocol streams instead ({@link NativeDb#watch}); there is no {@code send} there,
     * so a batch over a native connection does not compile.
     */
    public static final class WatchReq<C> extends Watched<C> implements Request<Changes<C>> {
        private Integer limit;

        WatchReq(Conn conn, List<CanWatch<C>> paths) {
            super(conn, paths);
        }

        /** From {@code start}, {@code now} (the default) or a record's position. */
        public WatchReq<C> from(String position) {
            this.from = position;
            return this;
        }

        public WatchReq<C> limit(int n) {
            this.limit = n;
            return this;
        }

        /**
         * One batch: the changes after {@code from} up to {@code limit}, and the position after them
         * ({@code GET /v1/changes}).
         */
        @Override
        public Changes<C> send() {
            JsonNode v = conn.changes(texts(), from, limit);
            Map<String, ModelType<? extends C>> t = types();
            List<Change<C>> out = new ArrayList<>();
            for (JsonNode c : v.path("changes")) {
                out.add(Change.of(c, t, conn::layoutFields));
            }
            return new Changes<>(List.copyOf(out), v.path("position").asText(""));
        }
    }

    /**
     * A watch of the change stream over the native protocol ({@link NativeDb#watch}): {@link
     * #stream} delivers the changes as they come. Over HTTP, read batches with {@link
     * HttpDb#watch}; there is no {@code stream} there, so it does not compile.
     */
    public static final class StreamReq<C> extends Watched<C> {
        StreamReq(Conn conn, List<CanWatch<C>> paths) {
            super(conn, paths);
        }

        /** From {@code start}, {@code now} (the default) or a record's position. */
        public StreamReq<C> from(String position) {
            this.from = position;
            return this;
        }

        /** The changes as they come, until the stream is closed (it is then cancelled). */
        public ChangeStream<C> stream() {
            return new ChangeStream<>(conn.stream(texts(), from), types(), conn::layoutFields);
        }
    }

    /** The change stream over the native protocol. */
    public static final class ChangeStream<C> implements java.util.Iterator<Change<C>>, AutoCloseable {
        private final NativeClient.Changes inner;
        private final Map<String, ModelType<? extends C>> types;
        private final java.util.function.Function<String, List<ModelType.Numbered>> layouts;

        ChangeStream(
                NativeClient.Changes inner,
                Map<String, ModelType<? extends C>> types,
                java.util.function.Function<String, List<ModelType.Numbered>> layouts) {
            this.inner = inner;
            this.types = types;
            this.layouts = layouts;
        }

        @Override
        public boolean hasNext() {
            return inner.hasNext();
        }

        @Override
        public Change<C> next() {
            return Change.of(inner.next().toJson(), types, layouts);
        }

        @Override
        public void close() {
            inner.close();
        }
    }

    /** A node of any type. */
    public static final class UntypedGet implements Request<Node> {
        private final Conn conn;
        private final Path p;
        private final Map<String, String> params = new LinkedHashMap<>();

        UntypedGet(Conn conn, Path p) {
            this.conn = conn;
            this.p = p;
        }

        public UntypedGet tree() {
            params.put("tree", "true");
            return this;
        }

        public UntypedGet asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        @Override
        public Node send() {
            return Node.of(conn.read(p, params, false));
        }
    }
}
