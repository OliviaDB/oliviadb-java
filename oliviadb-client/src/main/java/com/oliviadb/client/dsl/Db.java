// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.RootBatches;
import com.oliviadb.client.Snapshot;
import com.oliviadb.client.internal.Async;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * A typed database over HTTP ({@link OliviaDbClient}) or the native protocol ({@link NativeClient});
 * the generated {@code <Schema>Db} is one. Reads end with {@code send()}; writes run immediately.
 *
 * <p><b>Threads.</b> A {@code Db} is thread-safe: create one per process over a shared client and
 * use it from every thread. The request builders it returns ({@code get}, {@code list}, ...) and
 * the {@link Txn} that {@link #txn}'s function receives belong to the calling thread: a
 * transaction is collected by one function call and sent as one request, so there is no
 * transaction bound to a thread and no transaction object to share ({@link #begin} and {@link
 * #commit} let a framework bind one). Its lifecycle is its
 * client's: close the {@link NativeClient} when the application stops.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.dsl.Db;
 * import com.oliviadb.client.dsl.Path;
 * import java.net.URI;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     Db db = new Db(client);
 *     var row = db.getUntyped(Path.root("Customer").level("C1")).send();
 *     System.out.println(row);
 * }
 * }
 */
public class Db {
    /** How often {@link #txn} runs its function again after a 412. */
    public static final int TXN_RETRIES = 3;

    private final Conn conn;

    /** Creates a typed database facade over HTTP using {@code client}. */
    public Db(OliviaDbClient client) {
        this.conn = new Conn((JsonTransport) client);
    }

    /**
     * Requests answered by a transport: the embedded engine of {@code oliviadb-embedded}, or any
     * other implementation of the network API's routes.
     */
    public Db(JsonTransport transport) {
        this.conn = new Conn(transport);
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
    /**
     * The page after {@code page} (OliviaDB/oliviadb#99): the same listing after its {@code next}, read at the
     * page's version so the pages are one snapshot; empty after the last page. Only a page a listing read has a
     * continuation ({@link IllegalStateException} for one built by hand).
     */
    public <T> java.util.Optional<Page<T>> next(Page<T> page) {
        return page.following();
    }

    /** Starts a node or subtree read request for path {@code p} (call {@code send()} or chain {@code tree()}). */
    public <M, P extends CanTree & NodePath<M>> TreeGet<M> get(P p) {
        return new TreeGet<>(conn, p);
    }

    /** Read a node. */
    public <M, P extends CanGet & NodePath<M>> Get<M> get(P p) {
        return new Get<>(conn, p);
    }

    /**
     * Several nodes in one request and one snapshot ({@code POST /v1/aggregates:batchGet}): one
     * item per path in the order given, so a node the profile does not grant, or that is not
     * there, fails alone ({@link Batch.Item#error()}). At most 100 paths (10 with {@code tree()}).
     * Every path is of one model type. A read: it is sent again after a lost answer. An empty
     * collection makes no request.
     */
    public <M, P extends CanGet & NodePath<M>> BatchGet<M> getAll(java.util.Collection<? extends P> paths) {
        return new BatchGet<>(conn, List.copyOf(paths));
    }

    /** A page of a listing. */
    public <M, C extends CanList & CollPath<M, ?>> ListReq<M> list(C c) {
        var req = new ListReq<M>(
                conn,
                c.path(),
                c.type()::decode,
                c.grantLimit().isPresent() ? c.grantLimit().getAsInt() : null);
        if (c instanceof CanFilter<?> filter) {
            req.whereType = filter.where().getClass();
        }
        return req;
    }

    /**
     * A listing filtered by field values: {@code db.list(Entries, w -> w.memo("m"))}. The page
     * holds at most {@code limit} <b>matches</b>; it can hold fewer, even none, and still have a
     * {@code next} (native-protocol.md 4.6): stop on {@code next() == null}, never on an empty
     * {@code nodes()} ({@code all()} and {@code pages()} do that for you).
     */
    public <M, W extends Where, C extends CanFilter<W> & CollPath<M, ?>> ListReq<M> list(
            C c, java.util.function.UnaryOperator<W> where) {
        return list(c).where(where.apply(c.where()));
    }

    /**
     * A range of an index that is not unique: {@code db.range(Index.bookByTitlePriceRange(t)).from(2).to(3).page()}.
     * The key's parts are equal; {@code from}, {@code to} (both ends included) or {@code prefix}
     * bound the parts after them (native-protocol.md 4.5).
     */
    public <R> RangeReq<R> range(Many<R> k) {
        return new RangeReq<>(conn, k);
    }

    /** A range of an index. */
    public static final class RangeReq<R> {
        private final Conn conn;
        private final Many<R> k;
        private final Map<String, String> params = new LinkedHashMap<>();

        RangeReq(Conn conn, Many<R> k) {
            this.conn = conn;
            this.k = k;
            if (!k.key().isEmpty()) {
                params.put("key", k.key());
            }
        }

        /** The entries whose parts after the key's sort at or after these. */
        public RangeReq<R> from(Object... parts) {
            params.put("from", Path.levelOf(parts));
            return this;
        }

        /** At or before these; fewer parts than the index has left include every entry that starts with them. */
        public RangeReq<R> to(Object... parts) {
            params.put("to", Path.levelOf(parts));
            return this;
        }

        /** Instead of from and to: the first part after the key's is an ascending string that starts with this. */
        public RangeReq<R> prefix(String text) {
            params.put("prefix", Path.enc(text));
            return this;
        }

        /** After a page's {@code next}, as given. */
        public RangeReq<R> afterNext(String next) {
            params.put("after", next);
            return this;
        }

        /** At most {@code n} hits per page, from 1 to 1000. */
        public RangeReq<R> limit(int n) {
            if (n < 1 || n > 1000) {
                throw new IllegalArgumentException("limit " + n + ": expected 1 to 1000");
            }
            params.put("limit", Integer.toString(n));
            return this;
        }

        /** Pins the range lookup to snapshot version {@code v}. */
        public RangeReq<R> asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        /**
         * One page. The server examines at most 10 000 entries per call, so a page may hold fewer
         * than {@code limit} hits and still have a {@code next}.
         */
        public LookupPage<R> page() {
            Conn.HitPage p = conn.lookupPage(k.index(), params);
            return new LookupPage<>(hits(k.root(), p.hits(), conn::layoutFields), p.next(), p.version());
        }

        /** How many entries of the range the profile shows: the sum of the pages, at one version. */
        public long count() {
            Map<String, String> q = new LinkedHashMap<>(params);
            q.remove("after");
            PinnedWalk walk = new PinnedWalk(q, false);
            long total = 0;
            while (true) {
                JsonNode v = walk.count(conn, true, k.index());
                total += v.path("count").asLong(0);
                JsonNode n = v.get("next");
                if (n == null || !n.isTextual()) {
                    return total;
                }
                walk.advance(v, n.textValue());
            }
        }
    }

    /**
     * The node an index with {@code unique} finds, or empty: its path (for an index on a child type,
     * which child), its record's path and the record's root. The root is null when the profile does
     * not show it, as with {@link #lookup(Many)}.
     */
    public <R> Request<Optional<LookupHit<R>>> lookup(Unique<R> k) {
        return request(
                () -> firstHit(k.root(), conn.lookup(k.index(), k.key()), conn::layoutFields),
                () -> Async.compose(
                        conn.lookupAsync(k.index(), k.key()),
                        hits -> conn.decodeAsync(layouts -> firstHit(k.root(), hits, layouts))));
    }

    /** Every node an index that is not unique finds. */
    public <R> Request<List<LookupHit<R>>> lookup(Many<R> k) {
        return request(
                () -> hits(k.root(), conn.lookup(k.index(), k.key()), conn::layoutFields),
                () -> Async.compose(
                        conn.lookupAsync(k.index(), k.key()),
                        found -> conn.decodeAsync(layouts -> hits(k.root(), found, layouts))));
    }

    private static <R> LookupHit<R> hit(
            ModelType<R> root, Conn.Hit h, Function<String, List<ModelType.Numbered>> layouts) {
        return new LookupHit<>(h.path(), h.record(), h.root() == null ? null : root.decode(h.root(), layouts));
    }

    private static <R> Optional<LookupHit<R>> firstHit(
            ModelType<R> root, List<Conn.Hit> hits, Function<String, List<ModelType.Numbered>> layouts) {
        return hits.isEmpty() ? Optional.empty() : Optional.of(hit(root, hits.get(0), layouts));
    }

    private static <R> List<LookupHit<R>> hits(
            ModelType<R> root, List<Conn.Hit> hits, Function<String, List<ModelType.Numbered>> layouts) {
        List<LookupHit<R>> out = new ArrayList<>();
        for (Conn.Hit h : hits) {
            out.add(hit(root, h, layouts));
        }
        return out;
    }

    /** Ranked text search over an aggregate. */
    public <H> SearchReq<H> search(Searchable<H> s, String text) {
        return new SearchReq<>(conn, s, text);
    }

    /**
     * Set the node: insert it when it does not exist, update it when it does, in one transaction
     * ({@code put} operation; OliviaDB/oliviadb#115). {@code path} names the node and {@code
     * collection} gives the insert model; the key of {@code node} must be {@code path}'s. The
     * server checks the insert or update grant as applicable, and an update sets every field of
     * {@code node} (an optional field that is null is cleared; existing children stay). Written.results()[0].op() says which it was ({@code
     * insert} or {@code update}). Not sent again after a lost answer (it writes).
     */
    public <M, N, P extends NodePath<M>, C extends CanPut & CollPath<M, N>> Written put(P path, C collection, N node) {
        Txn t = begin();
        t.put(path, collection, node);
        return commit(t);
    }

    /** Insert a node immediately. */
    public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n) {
        return insert(c, n, null);
    }

    /** Insert a node immediately, placing it among twins with its key. */
    public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n, Position position) {
        InsertOp op = insertOp(c, n, position);
        return written(conn.write("POST", op.path(), op.body()));
    }

    /** {@link #insertMany(CollPath, List, int, int)} with chunks of 100, one after another. */
    public <M, N, C extends CanInsert & CollPath<M, N>> InsertedMany insertMany(C c, List<N> items) {
        return insertMany(c, items, 100, 1);
    }

    /**
     * Insert many nodes: they are cut into chunks (at most 1000 nodes), each chunk one transaction
     * ({@code POST /v1/txn}), all or none, so a failed chunk fails its nodes together. Under the
     * default {@code txn scope aggregate} a transaction may write one aggregate record only: a chunk
     * that holds several roots is refused (403, nothing applied) and is then sent again as one
     * transaction for each run of nodes of the same root (give the nodes grouped by root, a root
     * with its children, to fill the transactions; later chunks are cut that way at once). A chunk must fit the profile's bound
     * on a transaction ({@code txn scope ... max N records}): a larger one is refused (413
     * {@code txn-too-large}, nothing applied) and is sent again in halves, down to one node (one that is too
     * large alone fails); {@code chunk} set to the bound avoids the refusals. The outcome
     * of every node comes back in the order given. With {@code concurrency} 1 the chunks go one
     * after another and the first failed chunk stops the rest ({@code sent} false for the nodes
     * not sent); with more, up to that many chunks are in flight, every chunk is attempted, and the
     * nodes are inserted in no fixed order. A write that was sent and got no answer is not sent
     * again: its chunk fails with {@code OutcomeUnknownException}, read before you write again. A
     * busy server (429, 503) is waited for by the client's own retry rules; nothing else is retried
     * here, so a bulk load slows itself by lowering {@code concurrency}.
     */
    public <M, N, C extends CanInsert & CollPath<M, N>> InsertedMany insertMany(
            C c, List<N> items, int chunk, int concurrency) {
        List<ObjectNode> ops = new java.util.ArrayList<>();
        for (N n : items) {
            InsertOp op = insertOp(c, n, null);
            ObjectNode o =
                    Conn.object().put("op", "insert").put("path", op.path().text());
            o.setAll(op.body());
            ops.add(o);
        }
        int size = Math.max(1, Math.min(chunk, 1000));
        int chunks = (ops.size() + size - 1) / size;
        List<String> paths = new java.util.ArrayList<>();
        ops.forEach(o -> paths.add(o.path("path").asText()));
        InsertedMany.Item[] outcomes = new InsertedMany.Item[ops.size()];
        // The default `txn scope aggregate` refuses a chunk that writes two aggregate records (403):
        // it is then sent as one transaction for each run of the same root, and later chunks are
        // cut that way at once (OliviaDB/oliviadb#269).
        java.util.concurrent.atomic.AtomicBoolean byRoot = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger next = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable worker = () -> {
            while (true) {
                if (concurrency <= 1 && stop.get()) {
                    return;
                }
                int i = next.getAndIncrement();
                if (i >= chunks) {
                    return;
                }
                for (RootBatches.Result r : RootBatches.send(
                        paths,
                        i * size,
                        Math.min(ops.size(), (i + 1) * size),
                        (s, e) -> {
                            ObjectNode body = Conn.object();
                            ArrayNode arr = body.putArray("ops");
                            ops.subList(s, e).forEach(arr::add);
                            conn.txn(body);
                        },
                        byRoot,
                        concurrency <= 1)) {
                    if (!r.sent()) {
                        continue;
                    }
                    if (r.error() != null) {
                        stop.set(true);
                    }
                    InsertedMany.Item item = new InsertedMany.Item(r.error() == null, true, r.error());
                    for (int k = r.start(); k < r.end(); k++) {
                        outcomes[k] = item;
                    }
                    // The refusal names the operation it came from: that node is the cause, the rest
                    // of the transaction failed with it (OliviaDB/oliviadb#359).
                    if (r.error() instanceof com.oliviadb.client.OliviaDbException ex
                            && ex.opIndex().isPresent()
                            && r.start() + ex.opIndex().getAsInt() < r.end()) {
                        outcomes[r.start() + ex.opIndex().getAsInt()] =
                                new InsertedMany.Item(false, true, r.error(), true);
                    }
                }
            }
        };
        int threads = Math.max(1, Math.min(concurrency, chunks));
        List<Thread> started = new java.util.ArrayList<>();
        for (int k = 1; k < threads; k++) {
            Thread t = new Thread(worker, "oliviadb-insert-many");
            t.setDaemon(true);
            t.start();
            started.add(t);
        }
        worker.run();
        for (Thread t : started) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while inserting", e);
            }
        }
        List<InsertedMany.Item> out = new java.util.ArrayList<>();
        for (InsertedMany.Item item : outcomes) {
            out.add(item != null ? item : new InsertedMany.Item(false, false, null));
        }
        return new InsertedMany(out);
    }

    /** Updates the node at {@code p} using pre-built {@code patch}. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written updateWith(P p, X patch) {
        return written(conn.write("PATCH", stable(p), patch.body(p.type())));
    }

    /** {@code update(path, a -> a.setStatus(..).addBalance(..))}: the patch from an empty one. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written update(P p, UnaryOperator<X> f) {
        return updateWith(p, f.apply(p.patch()));
    }

    /** Delete a node immediately, failing if it does not exist. */
    public <M, P extends CanDelete & NodePath<M>> Written delete(P p) {
        return written(conn.write("DELETE", stable(p), Conn.object()));
    }

    /** Delete a node immediately. A missing node deletes nothing instead of answering 404. */
    public <M, P extends CanDelete & NodePath<M>> Written deleteIfExists(P p) {
        Txn t = begin();
        t.deleteIfExists(p);
        return commit(t);
    }

    /**
     * One-node writes under an idempotency key: {@code db.idempotent(key).insert(..)}. A repeat of the write under
     * the key answers the stored result ({@code Written.replayed()}) and writes nothing, and a request that got no
     * answer is sent again under it. One key is one write: another write under it is refused (409
     * {@code idempotency-conflict}). OliviaDB/oliviadb#322.
     *
     * @param idempotencyKey 1 to 255 characters; printable ASCII over HTTP
     */
    public Keyed idempotent(String idempotencyKey) {
        Txn.checkKey(idempotencyKey);
        return new Keyed(idempotencyKey);
    }

    /**
     * One-node writes under a transaction handle the caller made and stored before the call (capability
     * {@code txn.id}): {@code db.withTxnId(TxnId.create("Customer/C1")).update(..)}. Without it every write
     * without an idempotency key gets a fresh handle of the client's own. One handle is one write.
     *
     * @param txnId the handle
     */
    public Handled withTxnId(String txnId) {
        return new Handled(java.util.Objects.requireNonNull(txnId));
    }

    /**
     * What became of the write with this handle: {@code state} {@code committed}, {@code refused} or {@code
     * never}. {@code never} closes the handle: a first request still on its way is then refused. A retryable
     * conflict ({@code in-progress}), a 503 or a 504 is no outcome: ask again.
     */
    public JsonNode outcome(String txnId) {
        return conn.txn(Conn.object().put("lookup", true).put("txn_id", java.util.Objects.requireNonNull(txnId)));
    }

    /** The one-node writes under one transaction handle ({@link Db#withTxnId}). */
    public final class Handled {
        private final String id;

        private Handled(String id) {
            this.id = id;
        }

        /** Inserts {@code n} into collection {@code c} under this transaction handle. */
        public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n) {
            return insert(c, n, null);
        }

        /** Inserts {@code n} into collection {@code c} at {@code position} under this transaction handle. */
        public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n, Position position) {
            InsertOp op = insertOp(c, n, position);
            return written(conn.writeHandled("POST", op.path(), op.body(), id));
        }

        /** Upserts {@code node} at {@code path} within {@code collection} under this transaction handle. */
        public <M, N, P extends NodePath<M>, C extends CanPut & CollPath<M, N>> Written put(
                P path, C collection, N node) {
            Txn t = begin();
            t.txnId(id);
            t.put(path, collection, node);
            return commit(t);
        }

        /** Updates node {@code p} with pre-built {@code patch} under this transaction handle. */
        public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written updateWith(P p, X patch) {
            return written(conn.writeHandled("PATCH", stable(p), patch.body(p.type()), id));
        }

        /** Updates node {@code p} with the patch built by {@code f} under this transaction handle. */
        public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written update(P p, UnaryOperator<X> f) {
            return updateWith(p, f.apply(p.patch()));
        }

        /** Deletes node {@code p} under this transaction handle (404 if absent). */
        public <M, P extends CanDelete & NodePath<M>> Written delete(P p) {
            return written(conn.writeHandled("DELETE", stable(p), Conn.object(), id));
        }

        /** Deletes node {@code p} under this transaction handle if it exists (no-op if absent). */
        public <M, P extends CanDelete & NodePath<M>> Written deleteIfExists(P p) {
            Txn t = begin();
            t.txnId(id);
            t.deleteIfExists(p);
            return commit(t);
        }
    }

    /** The one-node writes under one idempotency key ({@link Db#idempotent}). */
    public final class Keyed {
        private final String key;

        private Keyed(String key) {
            this.key = key;
        }

        /** Inserts {@code n} into collection {@code c} under this idempotency key. */
        public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n) {
            return insert(c, n, null);
        }

        /** Inserts {@code n} into collection {@code c} at {@code position} under this idempotency key. */
        public <M, N, C extends CanInsert & CollPath<M, N>> Written insert(C c, N n, Position position) {
            InsertOp op = insertOp(c, n, position);
            return written(conn.write("POST", op.path(), op.body(), key));
        }

        /** Upserts {@code node} at {@code path} within {@code collection} under this idempotency key. */
        public <M, N, P extends NodePath<M>, C extends CanPut & CollPath<M, N>> Written put(
                P path, C collection, N node) {
            Txn t = begin();
            t.idempotencyKey(key);
            t.put(path, collection, node);
            return commit(t);
        }

        /** Updates node {@code p} with pre-built {@code patch} under this idempotency key. */
        public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written updateWith(P p, X patch) {
            return written(conn.write("PATCH", stable(p), patch.body(p.type()), key));
        }

        /** Updates node {@code p} with the patch built by {@code f} under this idempotency key. */
        public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Written update(P p, UnaryOperator<X> f) {
            return updateWith(p, f.apply(p.patch()));
        }

        /** Deletes node {@code p} under this idempotency key (404 if absent). */
        public <M, P extends CanDelete & NodePath<M>> Written delete(P p) {
            return written(conn.write("DELETE", stable(p), Conn.object(), key));
        }

        /** Deletes node {@code p} under this idempotency key if it exists (no-op if absent). */
        public <M, P extends CanDelete & NodePath<M>> Written deleteIfExists(P p) {
            Txn t = begin();
            t.idempotencyKey(key);
            t.deleteIfExists(p);
            return commit(t);
        }
    }

    /** A node of any type, by an untyped path. */
    public UntypedGet getUntyped(Path p) {
        return new UntypedGet(conn, p);
    }

    /** A page of a listing, by an untyped path. */
    public ListReq<Node> listUntyped(Path p) {
        return new ListReq<>(conn, p, (n, layouts) -> Node.of(n), null);
    }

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
        return sendTxn(t);
    }

    private Written sendTxn(Txn t) {
        t.seal();
        if (t.ops.isEmpty()) {
            return new Written(0, null);
        }
        return resolve(t, conn.txn(txnBody(t)));
    }

    static ObjectNode txnBodyOf(Txn t) {
        return txnBody(t);
    }

    private static ObjectNode txnBody(Txn t) {
        ObjectNode body = Conn.object();
        ArrayNode ops = body.putArray("ops");
        t.ops.forEach(ops::add);
        if (t.idempotencyKey() != null) {
            body.put("idempotency_key", t.idempotencyKey());
        }
        if (t.txnId() != null) {
            body.put("txn_id", t.txnId());
        }
        return body;
    }

    private static Written resolve(Txn t, JsonNode json) {
        Written answer = written(json);
        t.bindings.forEach(bound -> bound.resolve(answer));
        return answer;
    }

    /** Tell {@code o} of every request this {@code Db} makes from now on (null: none). */
    public Db observe(RequestObserver o) {
        conn.observer = o;
        return this;
    }

    /** Add an observer without replacing other observers or the one set by {@link #observe}. */
    public Db addObserver(RequestObserver o) {
        conn.observers.addIfAbsent(java.util.Objects.requireNonNull(o));
        return this;
    }

    /**
     * Add a hook that is told when each request starts and ends and can make a span or an
     * observation current while it is sent ({@link RequestInstrumentation}).
     */
    public Db instrument(RequestInstrumentation i) {
        conn.instrumentation.addIfAbsent(java.util.Objects.requireNonNull(i));
        return this;
    }

    /** Remove a hook added by {@link #instrument}. */
    public Db removeInstrumentation(RequestInstrumentation i) {
        conn.instrumentation.remove(i);
        return this;
    }

    /** Remove an observer added by {@link #addObserver}. */
    public Db removeObserver(RequestObserver o) {
        conn.observers.remove(o);
        return this;
    }

    /**
     * The stored result of the transaction sent under {@code idempotencyKey}, without writing (spec
     * {@code schema.md} 6.4): empty when no request with the key has committed, so sending it is safe;
     * a retryable {@code ConflictException} (409 {@code in-progress}) while one is running. Ask before
     * building a transaction from data you read. Needs a server of 0.7 or later.
     *
     * @param idempotencyKey 1 to 255 characters
     * @return the stored result, {@code replayed()} true
     */
    public java.util.Optional<Written> txnResult(String idempotencyKey) {
        Txn.checkKey(idempotencyKey);
        ObjectNode body = Conn.object().put("idempotency_key", idempotencyKey).put("lookup", true);
        try {
            return java.util.Optional.of(written(conn.txn(body)));
        } catch (OliviaDbException.NotFoundException e) {
            return java.util.Optional.empty();
        } catch (OliviaDbException.InvalidRequestException e) {
            throw lookupRefused(conn, e);
        }
    }

    /** The capability of a server that answers {@code txnResult} (spec native-protocol.md 5). */
    private static final String LOOKUP = "txn.idempotency-lookup";

    /**
     * A server before 0.7 refuses {@code lookup} in its own words, so the answer is not read: it also
     * lacks the capability (spec sdk-dsl.md 3). {@code features} is what the server lists, or null
     * when that could not be asked: then the refusal stands.
     */
    static OliviaDbException lookupRefused(OliviaDbException e, JsonNode features) {
        if (features == null || !features.isArray()) {
            return e;
        }
        for (JsonNode name : features) {
            if (LOOKUP.equals(name.asText())) {
                return e;
            }
        }
        ObjectNode problem = ((ObjectNode) e.problem().deepCopy())
                .put("detail", "txnResult needs a server of 0.7 or later (capability " + LOOKUP + ")");
        return new OliviaDbException.NotSupportedException(e.status(), problem);
    }

    /** {@link #lookupRefused(OliviaDbException, JsonNode)} with what the server lists now. */
    static OliviaDbException lookupRefused(Conn conn, OliviaDbException e) {
        JsonNode features;
        try {
            features = conn.features();
        } catch (OliviaDbException | UnsupportedOperationException notAsked) {
            features = null;
        }
        return lookupRefused(e, features);
    }

    /** {@link #txnResult} without blocking the caller. */
    public CompletableFuture<java.util.Optional<Written>> txnResultAsync(String idempotencyKey) {
        Txn.checkKey(idempotencyKey);
        ObjectNode body = Conn.object().put("idempotency_key", idempotencyKey).put("lookup", true);
        CompletableFuture<java.util.Optional<Written>> result = new CompletableFuture<>();
        conn.txnAsync(body).whenComplete((answer, failed) -> {
            if (failed == null) {
                try {
                    result.complete(java.util.Optional.of(written(answer)));
                } catch (RuntimeException e) {
                    result.completeExceptionally(e);
                }
                return;
            }
            Throwable cause = Async.cause(failed);
            if (cause instanceof OliviaDbException.NotFoundException) {
                result.complete(java.util.Optional.empty());
            } else if (cause instanceof OliviaDbException.InvalidRequestException invalid) {
                conn.featuresAsync()
                        .whenComplete(
                                (features, notAsked) -> result.completeExceptionally(lookupRefused(invalid, features)));
            } else {
                result.completeExceptionally(cause);
            }
        });
        return result;
    }

    /**
     * Operations as one transaction, all or none: {@code f} collects them (reads in it are sent at
     * once), then they are sent as one {@code POST /v1/txn}. A 412 for a version this run read itself
     * ({@code t.read}, {@code t.updateChecked}, or {@code t.get} with the version given to {@code
     * unchangedSince}) runs {@code f} again, at most {@link #TXN_RETRIES} times, so {@code f}
     * <b>may run more than once</b> ({@link Txn#attempt()} is the number of the run): keep side
     * effects (mail, files, metrics) out of it and do them after {@code txn} returns; {@code
     * txnValue(f, retries)} sets the count ({@code 0}: one run, never again). A stale version that
     * the caller gave, or that {@code f} read outside {@code t}, is thrown at once and {@code f} is
     * not run again: it would be as stale the next time (OliviaDB/oliviadb#351). A 503
     * busy (not carried out) is sent again for up to 10 s. {@link Txn#get} is a plain read, not part
     * of the transaction. A failed field check is returned without retrying. No operations return a write with version zero
     * and no results, without contacting the server.
     */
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
        return txnValue(f, TXN_RETRIES);
    }

    /**
     * Collect and commit a transaction with at most {@code retries} additional attempts
     * (zero disables retries). Before the k-th retry after an unchanged precondition the call waits a random time of
     * 1 ms to min(20 * 2^(k-1), 200) ms.
     */
    public <T> Written.Done<T> txnValue(java.util.function.Function<Txn, T> f, int retries) {
        if (retries < 0) {
            throw new IllegalArgumentException("retries must be nonnegative");
        }
        long busyUntil = System.nanoTime() + BUSY_RETRY_NANOS;
        long busyPause = 50;
        List<ObjectNode> refused = null;
        OliviaDbException refusal = null;
        for (int remaining = retries; ; ) {
            Txn t = new Txn(this, retries - remaining + 1);
            T value = f.apply(t);
            if (refused != null && t.ops.equals(refused)) {
                // The refused request again (a version the caller gave): it cannot succeed.
                throw refusal;
            }
            try {
                return new Written.Done<>(value, sendTxn(t));
            } catch (OliviaDbException e) {
                long pause;
                if (isBusy(e) && System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(busyPause) < busyUntil) {
                    // Not carried out (a worker was not free): safe to send again, also a write.
                    pause = jittered(busyPause);
                    busyPause = Math.min(busyPause * 2, 1000);
                } else if (remaining > 0 && t.txnId() == null && retryUnchanged(t, e) && t.mayRunAgain(e)) {
                    remaining--;
                    refused = new ArrayList<>(t.ops);
                    refusal = e;
                    pause = retryDelay(retries - remaining);
                } else {
                    throw e;
                }
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while waiting to retry the transaction", interrupted);
                }
            }
        }
    }

    /**
     * Daemon threads of the transaction functions {@link #txnValueAsync} runs when the caller gives
     * no executor: a function may read ({@code t.get}) and so block its thread, which must not be a
     * thread of {@code ForkJoinPool.commonPool()}, shared by the whole JVM (parallel streams,
     * other futures): a handful of such functions would stall them all.
     */
    private static final Executor TXN_WORKERS = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "oliviadb-txn");
        t.setDaemon(true);
        return t;
    });

    /** Like {@link #txn}, assembling and committing without blocking the caller. */
    public CompletableFuture<Written> txnAsync(Consumer<Txn> f) {
        return txnAsync(f, TXN_WORKERS);
    }

    /** Like {@link #txnAsync(Consumer)}; the function runs on {@code executor}. */
    public CompletableFuture<Written> txnAsync(Consumer<Txn> f, Executor executor) {
        return Async.map(
                txnValueAsync(
                        t -> {
                            f.accept(t);
                            return null;
                        },
                        TXN_RETRIES,
                        executor),
                Written.Done::written);
    }

    /** Like {@link #txnValue}, with the default retry budget. */
    public <T> CompletableFuture<Written.Done<T>> txnValueAsync(Function<Txn, T> f) {
        return txnValueAsync(f, TXN_RETRIES);
    }

    /**
     * Assembles a transaction on a worker thread of this library (not the JVM's common pool);
     * reads made inside the function still block that worker. {@code f} <b>may run more than
     * once</b>: each unchanged-precondition retry collects a new transaction, so keep side effects
     * out of it. A timeout or cancellation does not roll back a write; verify its outcome before
     * trying it again.
     */
    public <T> CompletableFuture<Written.Done<T>> txnValueAsync(Function<Txn, T> f, int retries) {
        return txnValueAsync(f, retries, TXN_WORKERS);
    }

    /**
     * Like {@link #txnValueAsync(Function, int)}, with the function (and every run of it after an
     * unchanged-precondition retry) on {@code executor}: give one that may block.
     */
    public <T> CompletableFuture<Written.Done<T>> txnValueAsync(Function<Txn, T> f, int retries, Executor executor) {
        if (retries < 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("retries must be nonnegative"));
        }
        java.util.Objects.requireNonNull(executor, "executor");
        var result = new CompletableFuture<Written.Done<T>>();
        try {
            executor.execute(() -> txnAttempt(
                    f, retries, retries, result, executor, new AsyncRetry(System.nanoTime() + BUSY_RETRY_NANOS)));
        } catch (RuntimeException rejected) {
            result.completeExceptionally(rejected);
        }
        return result;
    }

    private <T> void txnAttempt(
            Function<Txn, T> f,
            int retries,
            int remaining,
            CompletableFuture<Written.Done<T>> result,
            Executor executor,
            AsyncRetry state) {
        int attempt = retries - remaining + 1;
        if (result.isDone()) {
            return;
        }
        Txn t = new Txn(this, attempt);
        try {
            T value = f.apply(t);
            if (result.isDone()) {
                return;
            }
            if (t.ops.isEmpty()) {
                result.complete(new Written.Done<>(value, new Written(0, null)));
                return;
            }
            if (state.refused != null && t.ops.equals(state.refused)) {
                result.completeExceptionally(state.refusal); // the refused request again cannot succeed
                return;
            }
            var active = Async.map(conn.txnAsync(txnBody(t)), json -> resolve(t, json));
            Async.track(result, active);
            active.whenComplete((answer, failure) -> {
                if (result.isDone()) {
                    return;
                }
                Throwable cause = Async.cause(failure);
                if (cause == null) {
                    result.complete(new Written.Done<>(value, answer));
                } else if (cause instanceof OliviaDbException e
                        && isBusy(e)
                        && System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(state.busyPause) < state.busyUntil) {
                    long pause = state.busyPause;
                    state.busyPause = Math.min(pause * 2, 1000);
                    CompletableFuture.delayedExecutor(jittered(pause), TimeUnit.MILLISECONDS, executor)
                            .execute(() -> txnAttempt(f, retries, remaining, result, executor, state));
                } else if (remaining > 0
                        && cause instanceof OliviaDbException e
                        && retryUnchanged(t, e)
                        && t.mayRunAgain(e)) {
                    state.refused = new ArrayList<>(t.ops);
                    state.refusal = e;
                    CompletableFuture.delayedExecutor(retryDelay(attempt), TimeUnit.MILLISECONDS, executor)
                            .execute(() -> txnAttempt(f, retries, remaining - 1, result, executor, state));
                } else {
                    result.completeExceptionally(cause);
                }
            });
        } catch (Throwable failure) {
            result.completeExceptionally(failure);
        }
    }

    /** What the asynchronous transaction keeps between its runs. */
    private static final class AsyncRetry {
        final long busyUntil;
        long busyPause = 50;
        List<ObjectNode> refused;
        OliviaDbException refusal;

        AsyncRetry(long busyUntil) {
            this.busyUntil = busyUntil;
        }
    }

    /** A time from the upper half of {@code pause}: callers refused together do not come back together. */
    static long jittered(long pause) {
        return java.util.concurrent.ThreadLocalRandom.current().nextLong(pause / 2, pause + 1);
    }

    /**
     * The pause before the {@code k}-th further run of a transaction function refused with a 412, in
     * ms: 1 to min(20 * 2^(k-1), 200), drawn evenly, so that writers of one record do not push each
     * other out (spec sdk-dsl.md 3, OliviaDB/oliviadb#351).
     */
    static long retryDelay(int k) {
        long end = Math.min(10L << Math.min(k, 5), 200);
        return java.util.concurrent.ThreadLocalRandom.current().nextLong(1, end + 1);
    }

    /** How long a transaction is sent again while the server answers 503 busy (not carried out). */
    static final long BUSY_RETRY_NANOS = TimeUnit.SECONDS.toNanos(10);

    private static boolean isBusy(OliviaDbException failure) {
        String type = failure.type();
        String kind = type.substring(type.lastIndexOf('/') + 1);
        return failure.status() == 503 && failure.retryable() && "busy".equals(kind);
    }

    private static boolean retryUnchanged(Txn txn, OliviaDbException failure) {
        String type = failure.type();
        String kind = type.substring(type.lastIndexOf('/') + 1);
        return failure.status() == 412
                && ("precondition-failed".equals(kind) || "not-yet-visible".equals(kind))
                && !failure.problem().has("field")
                && !failure.problem().has("op")
                && txn.ops.stream()
                        .anyMatch(op -> "unchanged".equals(op.path("op").asText()));
    }

    /**
     * The path of a node, checked to name the node's type (a path taken from a request body must
     * not steer a typed call to another type or level, OliviaDB/oliviadb#343).
     *
     * @throws IllegalArgumentException when it names another type or level
     */
    static Path typed(NodePath<?> p) {
        return p.path().requireType(p.type().tpath(), true);
    }

    /**
     * The path of a node a write names: {@link #typed}, and not by position. A twin addressed
     * {@code Twin.at(n)} ({@code @n} in the path) is whichever is the n-th when the write arrives,
     * so two concurrent "delete the first note" delete two notes; a write names the twin by its
     * ordinal ({@code Twin.ord}, stable), which a read gives (OliviaDB/oliviadb#352).
     *
     * @throws IllegalArgumentException for another type or level, or a position
     */
    static Path stable(NodePath<?> p) {
        Path path = typed(p);
        if (path.text().contains("@")) {
            throw new IllegalArgumentException(path.text()
                    + ": a write cannot address a twin by position (@n): it is whichever is n-th when the write"
                    + " arrives, and a concurrent insert or delete makes it another one; read the twin and use"
                    + " its ordinal (Twin.ord)");
        }
        return path;
    }

    <M> Versioned<M> readOne(NodePath<M> p, Map<String, String> params) {
        JsonNode v = conn.read(typed(p), params, false);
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
        // The path of a write of one operation: the answer's own, else its only result's.
        String path = p != null && p.isTextual()
                ? p.textValue()
                : results.size() == 1 ? results.get(0).path() : null;
        return new Written(
                version(v),
                path,
                List.copyOf(results),
                v.path("results_omitted").asBoolean(false),
                v.path("replayed").isBoolean() ? v.path("replayed").asBoolean() : null);
    }

    /** An insert's path (the collection's, with the new node's level) and body. */
    record InsertOp(Path path, ObjectNode body) {}

    static InsertOp insertOp(CollPath<?, ?> c, Object n, Position position) {
        return insertOp(c, n, position, false);
    }

    /** As above; {@code clearNulls}: an optional field that is null goes as {@code null} (a {@code put}, which writes the whole node). */
    static InsertOp insertOp(CollPath<?, ?> c, Object n, Position position, boolean clearNulls) {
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
        // An `auto per_parent` last key part is the server's: the level ends with `+` (spec/schema.md 4.11).
        int given = t.key().size() - (t.autoKey() ? 1 : 0);
        if (parts.size() != given) {
            throw new IllegalArgumentException(n.getClass().getName() + " does not give every key part of " + t.tpath()
                    + ": " + t.key().keySet() + (t.autoKey() ? " (the last is assigned by the server)" : ""));
        }
        String level = parts.isEmpty() ? null : Path.levelOf(parts.toArray());
        if (t.autoKey()) {
            level = level == null ? "+" : level + ",+";
        }
        ObjectNode body = Conn.object();
        body.set("fields", ModelType.encode(t.decl(), newFields(t, n), Conn.object(), true, clearNulls));
        JsonNode pos = position == null ? null : position.json(level);
        if (pos != null) {
            body.set("position", pos);
        }
        return new InsertOp(level == null ? c.path() : c.path().level(level), body);
    }

    static Map<String, Object> newFields(ModelType<?> type, Object value) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (var component : value.getClass().getRecordComponents()) {
            String name = component.getName();
            if (!type.key().containsKey(name)) {
                fields.put(name, ModelType.component(value, name));
            }
        }
        return fields;
    }

    /**
     * A request ready to send.
     *
     * @param <T> its answer
     */
    @FunctionalInterface
    public interface Request<T> {
        /** Executes this request synchronously and returns its decoded answer. */
        T send();

        /**
         * Start the request and return its future. The built-in requests use async I/O and
         * snapshot options at submission. An application-defined request defaults to offloading
         * its blocking {@link #send}; it can override this method.
         */
        default CompletableFuture<T> sendAsync() {
            return CompletableFuture.supplyAsync(this::send, Async.SOCKET_IO);
        }
    }

    private static <T> Request<T> request(Supplier<T> sync, Supplier<CompletableFuture<T>> async) {
        return new Request<>() {
            @Override
            public T send() {
                return sync.get();
            }

            @Override
            public CompletableFuture<T> sendAsync() {
                return async.get();
            }
        };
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

        /** At a time: the newest state at or before that moment (spec native-protocol.md 4.10; OliviaDB/oliviadb#325). */
        public Get<M> asOf(java.time.Instant t) {
            params.put("as_of", java.util.Objects.requireNonNull(t, "asOf").toString());
            return this;
        }

        @Override
        public M send() {
            return sendVersioned().model();
        }

        @Override
        public CompletableFuture<M> sendAsync() {
            return Async.map(sendVersionedAsync(), Versioned::model);
        }

        /** Asynchronously read the model and its version. */
        public CompletableFuture<Versioned<M>> sendVersionedAsync() {
            return Async.compose(
                    conn.readAsync(typed(p), Map.copyOf(params), false),
                    v -> conn.decodeAsync(layouts -> new Versioned<>(p.type().decode(v, layouts), version(v))));
        }

        /** The model and the version it was read at. */
        public Versioned<M> sendVersioned() {
            JsonNode v = conn.read(typed(p), params, false);
            return new Versioned<>(p.type().decode(v, conn::layoutFields), version(v));
        }
    }

    /** A listing page with the targets of a reference field ({@link ListReq#include}). */
    public static final class IncludeReq<M, T> implements Request<Included<M, T>> {
        private static final int BATCH = 100;
        private final Conn conn;
        private final ListReq<M> list;
        private final Function<M, Ref<T>> field;
        private final Function<Ref<T>, ? extends NodePath<T>> target;

        IncludeReq(
                Conn conn, ListReq<M> list, Function<M, Ref<T>> field, Function<Ref<T>, ? extends NodePath<T>> target) {
            this.conn = conn;
            this.list = list;
            this.field = field;
            this.target = target;
        }

        @Override
        public Included<M, T> send() {
            Page<M> page = list.send();
            Map<String, NodePath<T>> asked = new LinkedHashMap<>();
            for (M m : page.nodes()) {
                Ref<T> ref = field.apply(m);
                if (ref != null && !ref.text().isEmpty() && !asked.containsKey(ref.text())) {
                    asked.put(ref.text(), target.apply(ref));
                }
            }
            Map<String, T> targets = new LinkedHashMap<>();
            Map<String, OliviaDbException> failed = new LinkedHashMap<>();
            List<Map.Entry<String, NodePath<T>>> entries = List.copyOf(asked.entrySet());
            for (int i = 0; i < entries.size(); i += BATCH) {
                var chunk = entries.subList(i, Math.min(entries.size(), i + BATCH));
                var paths = chunk.stream().map(Map.Entry::getValue).toList();
                Batch<T> batch;
                try {
                    batch = new BatchGet<T>(conn, paths).asOf(page.version()).send();
                } catch (OliviaDbException refused) {
                    if (!refused.refusesAsOf()) {
                        throw refused;
                    }
                    batch = new BatchGet<T>(conn, paths).send();
                }
                for (int k = 0; k < chunk.size(); k++) {
                    Batch.Item<T> item = batch.items().get(k);
                    if (item.ok()) {
                        targets.put(chunk.get(k).getKey(), item.node());
                    } else {
                        failed.put(chunk.get(k).getKey(), item.error());
                    }
                }
            }
            return new Included<>(page, Map.copyOf(targets), Map.copyOf(failed));
        }
    }

    /** A batch of node reads ({@link Db#getAll}). */
    public static final class BatchGet<M> implements Request<Batch<M>> {
        private final Conn conn;
        private final List<? extends NodePath<M>> paths;
        private final Map<String, Object> options = new LinkedHashMap<>();

        BatchGet(Conn conn, List<? extends NodePath<M>> paths) {
            this.conn = conn;
            this.paths = paths;
        }

        /** Each node with its subtree (at most 10 paths). */
        public BatchGet<M> tree() {
            options.put("tree", true);
            return this;
        }

        /** With {@code tree()}: cut a listing with more than {@code n} children. */
        public BatchGet<M> each(int n) {
            options.put("tree", true);
            options.put("each", n);
            return this;
        }

        /** At a version. */
        public BatchGet<M> asOf(long v) {
            options.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        /** At a time: the newest state at or before that moment (OliviaDB/oliviadb#325). */
        public BatchGet<M> asOf(java.time.Instant t) {
            options.put("as_of", java.util.Objects.requireNonNull(t, "asOf").toString());
            return this;
        }

        @Override
        public Batch<M> send() {
            if (paths.isEmpty()) {
                return new Batch<>(List.of(), 0);
            }
            ObjectNode body = Conn.object();
            var asked = body.putArray("paths");
            paths.forEach(p -> asked.add(p.path().text()));
            options.forEach((k, v) -> {
                if (v instanceof Boolean b) {
                    body.put(k, b);
                } else if (v instanceof Integer i) {
                    body.put(k, i);
                } else {
                    body.put(k, v.toString());
                }
            });
            JsonNode answer = conn.batchGet(body);
            JsonNode results = answer.get("results");
            if (results == null || !results.isArray() || results.size() != paths.size()) {
                throw new DecodeException("batchGet: " + results + " for " + paths.size() + " paths");
            }
            List<Batch.Item<M>> items = new ArrayList<>();
            for (int i = 0; i < paths.size(); i++) {
                JsonNode r = results.get(i);
                String path = r.path("path").asText("");
                int status = r.path("status").asInt(0);
                if (status == 200) {
                    items.add(new Batch.Item<>(
                            path, paths.get(i).type().decode(r.get("node"), conn::layoutFields), null));
                } else {
                    JsonNode problem = r.path("error");
                    items.add(new Batch.Item<>(
                            path, null, OliviaDbException.of(status, problem.isObject() ? problem : Conn.object())));
                }
            }
            return new Batch<>(List.copyOf(items), version(answer));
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

        /** Read the subtree, with at most {@code n} children of each kind. */
        public TreeGet<M> each(int n) {
            tree();
            params.put("each", Integer.toString(n));
            return this;
        }

        @Override
        public TreeGet<M> asOf(long v) {
            super.asOf(v);
            return this;
        }

        /** At a time: the newest state at or before that moment (OliviaDB/oliviadb#325). */
        @Override
        public TreeGet<M> asOf(java.time.Instant t) {
            super.asOf(t);
            return this;
        }
    }

    /**
     * The pages of a count or an aggregate: each after the first reads at the first page's
     * version, as one snapshot, when the profile allows it; when the server answers 403 for
     * {@code as_of}, the walk goes on without it, over the data as they change
     * (OliviaDB/oliviadb#252). An {@code as_of} the caller set is never dropped.
     */
    private static final class PinnedWalk {
        private final Map<String, String> query;
        private boolean pinning;
        private final boolean required;

        PinnedWalk(Map<String, String> query, boolean required) {
            this.query = query;
            this.pinning = !query.containsKey("as_of");
            this.required = required;
        }

        JsonNode count(Conn conn, boolean lookup, String path) {
            try {
                return conn.count(lookup, path, query);
            } catch (OliviaDbException refused) {
                if (required || !pinning || !query.containsKey("as_of") || !refused.refusesAsOf()) {
                    throw refused;
                }
                pinning = false;
                query.remove("as_of");
                return conn.count(lookup, path, query);
            }
        }

        void advance(JsonNode answer, String next) {
            if (pinning) {
                query.putIfAbsent("as_of", Long.toUnsignedString(version(answer)));
            }
            query.put("after", next);
        }
    }

    /** A listing. */
    public static final class ListReq<M> implements Request<Page<M>> {
        private final Conn conn;
        private final Path path;
        private final BiFunction<JsonNode, Function<String, List<ModelType.Numbered>>, M> decode;
        private final Map<String, String> params = new LinkedHashMap<>();

        /** The {@code as_of} of {@link #params} may be dropped when the profile does not allow it. */
        private boolean softAsOf;

        /** {@link #snapshot}. */
        private boolean required;

        private final Integer grant;

        /** The generated {@code Where} of the collection, null for an untyped listing. */
        private Class<? extends Where> whereType;

        ListReq(
                Conn conn,
                Path path,
                BiFunction<JsonNode, Function<String, List<ModelType.Numbered>>, M> decode,
                Integer grant) {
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

        /** After the page that {@code cursor} came from: {@code db.list(c).after(page.cursor().orElseThrow())}. */
        public ListReq<M> after(Cursor cursor) {
            return afterNext(java.util.Objects.requireNonNull(cursor, "cursor").text());
        }

        /**
         * From the key with these first parts, included (native-protocol.md 4.6, {@code from}).
         * It combines with {@code after}: the later start wins on the server.
         */
        public ListReq<M> from(Object... parts) {
            params.put("from", Path.levelOf(parts));
            return this;
        }

        /**
         * In reverse key order ({@code order=desc}, native-protocol.md 4.6): with a limit, the
         * last nodes of the listing. Not for a tree read; a server that does not offer
         * {@code list.desc} refuses the request, and the refusal is thrown.
         */
        public ListReq<M> descending() {
            params.put("order", "desc");
            return this;
        }

        /** Sets the inclusive upper key bound for the listing. */
        public ListReq<M> to(Object... parts) {
            params.put("to", Path.levelOf(parts));
            return this;
        }

        /** Restricts the listing to keys starting with the given prefix parts. */
        public ListReq<M> prefix(Object... parts) {
            params.put("prefix", Path.levelOf(parts));
            return this;
        }

        /** At most {@code n} nodes, from 1 to 1000 and within the profile's grant. */
        public ListReq<M> limit(int n) {
            if (n < 1 || n > 1000) {
                throw new IllegalArgumentException("limit " + n + ": expected 1 to 1000 nodes");
            }
            if (grant != null && n > grant) {
                throw new IllegalArgumentException(
                        "limit " + n + ": the profile grants at most " + grant + " nodes per call of this listing");
            }
            params.put("limit", Integer.toString(n));
            return this;
        }

        /** Pins the listing to snapshot version {@code v}. */
        public ListReq<M> asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            softAsOf = false;
            return this;
        }

        /** At a time: the newest state at or before that moment (OliviaDB/oliviadb#325). */
        public ListReq<M> asOf(java.time.Instant t) {
            params.put("as_of", java.util.Objects.requireNonNull(t, "asOf").toString());
            softAsOf = false;
            return this;
        }

        /**
         * Reads at version {@code v} when the profile allows reads as of a version, and the current
         * data when it does not ({@code as_of allowed} is missing: the server answers 403): for a
         * continuation that wants its first page's snapshot but must also work on a normal profile
         * (OliviaDB/oliviadb#252). Once the profile has refused, the following pages are not
         * pinned either, so the walk sees the data as they change.
         */
        public ListReq<M> asOfIfAllowed(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            softAsOf = true;
            return this;
        }

        /**
         * Every page and total of this listing from one state, or the server's refusal (the profile does not say
         * {@code as_of allowed}; OliviaDB/oliviadb#324).
         */
        public ListReq<M> snapshot(Snapshot snapshot) {
            required = java.util.Objects.requireNonNull(snapshot, "snapshot") == Snapshot.REQUIRED;
            return this;
        }

        /** Keep the nodes that hold these values; {@code limit} is then the most matches of a page. */
        public ListReq<M> where(Where w) {
            if (whereType != null && !whereType.isInstance(w)) {
                throw new IllegalArgumentException("where " + w.getClass().getName() + ": this listing of "
                        + path.text() + " filters with " + whereType.getName() + " (OliviaDB/oliviadb#359)");
            }
            params.put("where", w.text());
            return this;
        }

        /**
         * How many nodes of the listing the profile shows (matching a {@code where}): the sum of
         * the pages of {@code limit} nodes examined, read at one version (native-protocol.md 4.6).
         */
        public long count() {
            Map<String, String> q = new LinkedHashMap<>(params);
            q.remove("after");
            PinnedWalk walk = new PinnedWalk(q, required);
            long total = 0;
            while (true) {
                JsonNode v = walk.count(conn, false, path.text());
                total += v.path("count").asLong(0);
                JsonNode n = v.get("next");
                if (n == null || !n.isTextual()) {
                    return total;
                }
                walk.advance(v, n.textValue());
            }
        }

        /**
         * The counts of the listing per distinct value of one to four keys (a field's name, or
         * {@link Group#month} and the like), in one read instead of a {@code count} per value: the pages are read
         * at one version and their groups merged, so a group is never cut at a page; the groups come in the order
         * the values first appear (OliviaDB/oliviadb#324).
         *
         * @param keys the grouped fields
         * @return the groups
         */
        public List<Group<Void>> groupBy(String... keys) {
            return groups(keys, null, null, (a, b) -> a);
        }

        /**
         * {@link #groupBy} with the exact sum of an integer field per group.
         *
         * @param field the summed field
         * @param keys the grouped fields
         * @return the groups
         */
        public List<Group<java.math.BigInteger>> groupSum(IntegerField<M, ?> field, String... keys) {
            return groups(
                    keys,
                    field.name(),
                    v -> v.isNumber() ? v.bigIntegerValue() : new java.math.BigInteger(v.asText()),
                    java.math.BigInteger::add);
        }

        /**
         * {@link #groupBy} with the exact sum of a decimal field per group.
         *
         * @param field the summed field
         * @param keys the grouped fields
         * @return the groups
         */
        public List<Group<java.math.BigDecimal>> groupSum(DecimalField<M> field, String... keys) {
            return groups(keys, field.name(), v -> new java.math.BigDecimal(v.asText()), java.math.BigDecimal::add);
        }

        private <S> List<Group<S>> groups(
                String[] keys, String summed, Function<JsonNode, S> read, java.util.function.BinaryOperator<S> add) {
            if (keys.length < 1 || keys.length > 4) {
                throw new IllegalArgumentException("groupBy takes one to four keys, not " + keys.length);
            }
            if (new java.util.HashSet<>(List.of(keys)).size() != keys.length) {
                throw new IllegalArgumentException("groupBy names a key twice");
            }
            Map<String, String> q = new LinkedHashMap<>(params);
            if (!q.containsKey("limit") && grant != null) {
                q.put("limit", Integer.toString(grant));
            }
            q.put("group_by", String.join(",", keys));
            q.put("count", "true");
            if (summed != null) {
                q.put("aggregate", "sum:" + summed);
            }
            Map<JsonNode, Group<S>> merged = new LinkedHashMap<>();
            String last = null;
            PinnedWalk walk = new PinnedWalk(q, required);
            while (true) {
                JsonNode v = walk.count(conn, false, path.text());
                if (!v.path("groups").isArray()) {
                    throw new DecodeException("groupBy: no groups in the answer (the server lacks group_by?)");
                }
                for (JsonNode g : v.path("groups")) {
                    Map<String, JsonNode> key = new LinkedHashMap<>();
                    for (String k : keys) {
                        key.put(k, g.path("key").path(k));
                    }
                    JsonNode value = g.path("aggregate").path("value");
                    S sum = summed == null || value.isMissingNode() || value.isNull() ? null : read.apply(value);
                    Group<S> page = new Group<>(key, g.path("count").asLong(), sum);
                    merged.merge(
                            g.path("key"),
                            page,
                            (a, b) -> new Group<>(
                                    a.key(),
                                    a.count() + b.count(),
                                    a.sum() == null
                                            ? b.sum()
                                            : b.sum() == null ? a.sum() : add.apply(a.sum(), b.sum())));
                }
                JsonNode n = v.get("next");
                if (n == null || !n.isTextual()) {
                    return new ArrayList<>(merged.values());
                }
                if (n.textValue().equals(last)) {
                    throw new DecodeException(
                            "the groupBy's next did not advance: stopped instead of reading the same page again");
                }
                last = n.textValue();
                walk.advance(v, n.textValue());
            }
        }

        /**
         * The least value of a field over the listing, empty for no value (an empty range, nothing
         * matching, every value absent): the minimum of the pages' minimums, each page {@code limit}
         * nodes examined, read at one version (native-protocol.md 4.7).
         */
        public <T extends Comparable<? super T>> Optional<T> min(OrderedField<M, T> field) {
            return extreme("min", field, -1);
        }

        /** The greatest value of a field over the listing, empty for no value (see {@link #min}). */
        public <T extends Comparable<? super T>> Optional<T> max(OrderedField<M, T> field) {
            return extreme("max", field, 1);
        }

        /**
         * The exact sum of an integer field over the listing, empty for no value: the sum of the
         * pages' sums at one version. A total that does not fit the server's 38 digits is 422
         * {@code aggregate overflow}, never a wrapped number.
         */
        public <T extends Comparable<? super T>> Optional<java.math.BigInteger> sum(IntegerField<M, T> field) {
            java.math.BigInteger[] total = new java.math.BigInteger[1];
            aggregate("sum", field.name(), v -> {
                java.math.BigInteger x = v.isNumber() ? v.bigIntegerValue() : new java.math.BigInteger(v.asText());
                total[0] = total[0] == null ? x : total[0].add(x);
            });
            return Optional.ofNullable(total[0]);
        }

        /** The exact sum of a decimal field over the listing, empty for no value (see the integer {@code sum}). */
        public Optional<java.math.BigDecimal> sum(DecimalField<M> field) {
            java.math.BigDecimal[] total = new java.math.BigDecimal[1];
            aggregate("sum", field.name(), v -> {
                java.math.BigDecimal x = new java.math.BigDecimal(v.asText());
                total[0] = total[0] == null ? x : total[0].add(x);
            });
            return Optional.ofNullable(total[0]);
        }

        /**
         * The order of the server: text by UTF-8 bytes, which is the order of code points ({@code
         * String.compareTo} orders by UTF-16 units and puts U+10000 before U+E000).
         */
        private static <T extends Comparable<? super T>> int order(T x, T y) {
            if (x instanceof String a && y instanceof String b) {
                int i = 0;
                int j = 0;
                while (i < a.length() && j < b.length()) {
                    int ca = a.codePointAt(i);
                    int cb = b.codePointAt(j);
                    if (ca != cb) {
                        return Integer.compare(ca, cb);
                    }
                    i += Character.charCount(ca);
                    j += Character.charCount(cb);
                }
                return Boolean.compare(i < a.length(), j < b.length());
            }
            return x.compareTo(y);
        }

        private <T extends Comparable<? super T>> Optional<T> extreme(String op, OrderedField<M, T> field, int keep) {
            List<T> best = new ArrayList<>(1);
            aggregate(op, field.name(), v -> {
                T x = field.read(v);
                if (best.isEmpty()) {
                    best.add(x);
                } else if (Integer.signum(order(x, best.get(0))) == keep) {
                    best.set(0, x);
                }
            });
            return best.isEmpty() ? Optional.empty() : Optional.ofNullable(best.get(0));
        }

        /**
         * Hands the non-null {@code value} of each page's aggregate to {@code fold} as the page
         * arrives (one accumulator, no per-page buffer; OliviaDB/oliviadb#233), the pages read at
         * one version. The first exception {@code fold} throws is thrown after the last page, so a
         * later failed read or a {@code next} that does not advance is reported first.
         */
        private void aggregate(String op, String field, java.util.function.Consumer<JsonNode> fold) {
            Map<String, String> q = new LinkedHashMap<>(params);
            if (!q.containsKey("limit") && grant != null) {
                q.put("limit", Integer.toString(grant));
            }
            q.put("aggregate", op + ":" + field);
            RuntimeException failed = null;
            String last = null;
            PinnedWalk walk = new PinnedWalk(q, required);
            while (true) {
                JsonNode v = walk.count(conn, false, path.text());
                JsonNode a = v.path("aggregate");
                if (!a.isObject()) {
                    throw new DecodeException(op + " of " + field + ": no aggregate in the answer " + v);
                }
                JsonNode value = a.get("value");
                if (failed == null && value != null && !value.isNull()) {
                    try {
                        fold.accept(value);
                    } catch (RuntimeException e) {
                        failed = e;
                    }
                }
                JsonNode n = v.get("next");
                if (n == null || !n.isTextual()) {
                    if (failed != null) {
                        throw failed;
                    }
                    return;
                }
                if (n.textValue().equals(last)) {
                    throw new DecodeException(
                            "the aggregate's next did not advance: stopped instead of reading the same page again");
                }
                last = n.textValue();
                walk.advance(v, n.textValue());
            }
        }

        /**
         * Also read the nodes a reference field of the listed nodes names (OliviaDB/oliviadb#116):
         * {@code db.list(Account.all()).include(Account::customer, Customer::of).send()} is one
         * listing and one batch read of the distinct customers at the listing's version, not one
         * read per account. {@code target} is the generated {@code of} of the target type, which
         * exists only where the profile grants a read of it. A target that cannot be read (not
         * granted, gone) is in {@link Included#failed()} and does not fail the page.
         */
        public <T, P extends CanGet & NodePath<T>> IncludeReq<M, T> include(
                Function<M, Ref<T>> field, Function<Ref<T>, P> target) {
            return new IncludeReq<>(conn, this, field, target);
        }

        /**
         * All matching nodes, fetched a page at a time on iteration. Further pages read at the
         * first page's version when the profile allows {@code as_of}; when it does not (the server
         * answers 403), the scan goes on without it and sees the data as they change meanwhile
         * (OliviaDB/oliviadb#252), as {@link #pages()} does. Each iterator starts an independent
         * scan with the options set when this method was called.
         */
        public Iterable<M> all() {
            return walk();
        }

        /**
         * {@link #all()} that says whether it was one state: {@code walk.oneState()} is true while every page read by
         * its last iterator came from one state (OliviaDB/oliviadb#324).
         */
        public Walk<M> walk() {
            Map<String, String> initial = Map.copyOf(params);
            boolean needed = required;
            boolean pins = pins();
            boolean[] one = {true};
            Iterable<M> items = () -> new Iterator<>() {
                private final Map<String, String> query = new LinkedHashMap<>(initial);
                private final Set<String> seen = new HashSet<>();
                private Iterator<M> items = List.<M>of().iterator();
                private boolean last;
                /** Whether the scan pins its pages to the first one's version, and may stop when refused. */
                private boolean pinning = pins;

                private boolean first = true;

                {
                    one[0] = true;
                    if (query.containsKey("after")) {
                        seen.add(query.get("after"));
                    }
                }

                private Page<M> read() {
                    try {
                        return readPage(query, false, true);
                    } catch (OliviaDbException refused) {
                        if (needed || !pinning || !query.containsKey("as_of") || !refused.refusesAsOf()) {
                            throw refused;
                        }
                        pinning = false;
                        query.remove("as_of");
                        return readPage(query, false, false);
                    }
                }

                @Override
                public boolean hasNext() {
                    while (!items.hasNext() && !last) {
                        Page<M> page = read();
                        one[0] &= page.oneState() && (first || query.containsKey("as_of"));
                        first = false;
                        String cursor = page.next();
                        if (cursor == null) {
                            last = true;
                        } else {
                            if (!seen.add(cursor)) {
                                last = true;
                                throw new DecodeException(path + ": listing repeated cursor " + cursor);
                            }
                            query.put("after", cursor);
                            if (pinning) {
                                query.putIfAbsent("as_of", Long.toUnsignedString(page.version()));
                            }
                        }
                        items = page.nodes().iterator();
                    }
                    return items.hasNext();
                }

                @Override
                public M next() {
                    if (!hasNext()) {
                        throw new NoSuchElementException();
                    }
                    return items.next();
                }
            };
            return new Walk<>() {
                @Override
                public Iterator<M> iterator() {
                    return items.iterator();
                }

                @Override
                public boolean oneState() {
                    return one[0];
                }
            };
        }

        /**
         * The listing a page at a time, for a backfill that must survive a crash
         * (OliviaDB/oliviadb#118): each page is read when the loop asks for it, and its {@link
         * Page#next()} is the checkpoint. When the page's nodes have been processed, store {@code
         * next}; after a crash start again with {@link #resume(String)} of the stored value and the
         * walk goes on after the last processed page. Ends after the page whose {@code next} is
         * null. Unlike {@link #all()} the pages are not one snapshot (no {@code as_of}, so the
         * profile need not allow it): a cursor is a key position, so nodes written meanwhile that
         * sort after it are read, and the ones the loop itself updates are not read again. A
         * crash between processing a page and storing its {@code next} repeats that page: make the
         * work of a page idempotent. A {@code next} that repeats is a {@link DecodeException}.
         *
         * <pre>{@code
         * String token = loadCheckpoint();            // null on the first run
         * ListReq<Account> list = db.list(Account.all()).limit(100);
         * for (Page<Account> page : (token == null ? list : list.resume(token)).pages()) {
         *     page.nodes().forEach(this::backfill);
         *     if (page.next() != null) {
         *         storeCheckpoint(page.next());
         *     }
         * }
         * }</pre>
         */
        public Iterable<Page<M>> pages() {
            Map<String, String> initial = Map.copyOf(params);
            return () -> new Iterator<>() {
                private final Map<String, String> query = new LinkedHashMap<>(initial);
                private final Set<String> seen = new HashSet<>();
                private boolean last;
                private boolean first = true;
                private boolean one = true;

                {
                    if (query.containsKey("after")) {
                        seen.add(query.get("after"));
                    }
                }

                @Override
                public boolean hasNext() {
                    return !last;
                }

                @Override
                public Page<M> next() {
                    if (last) {
                        throw new NoSuchElementException();
                    }
                    Page<M> page;
                    try {
                        one &= first || query.containsKey("as_of");
                        first = false;
                        page = readPage(query, false, one);
                    } catch (RuntimeException | Error e) {
                        last = true;
                        throw e;
                    }
                    String cursor = page.next();
                    if (cursor == null) {
                        last = true;
                    } else if (!seen.add(cursor)) {
                        last = true;
                        throw new DecodeException(path + ": listing repeated cursor " + cursor);
                    } else {
                        query.put("after", cursor);
                    }
                    return page;
                }
            };
        }

        /**
         * The listing continued from a {@code next} stored by an earlier run ({@link
         * Page#next()}): the same as {@link #afterNext(String)}.
         */
        public ListReq<M> resume(String token) {
            return afterNext(token);
        }

        /** A lazy sequential view of {@link #all()}; no remote iterator needs closing. */
        public Stream<M> stream() {
            return StreamSupport.stream(
                    Spliterators.spliteratorUnknownSize(all().iterator(), Spliterator.ORDERED), false);
        }

        @Override
        public Page<M> send() {
            return readPage(params, pins(), true);
        }

        @Override
        public CompletableFuture<Page<M>> sendAsync() {
            Map<String, String> query = Map.copyOf(params);
            boolean pin = pins();
            return Async.compose(
                    conn.readAsync(path, query, true),
                    v -> conn.decodeAsync(layouts -> page(v, layouts, query, pin, true)));
        }

        /** Whether the continuations pin the version they read the first page at (the caller named none). */
        private boolean pins() {
            return softAsOf || !params.containsKey("as_of");
        }

        /**
         * {@code pin}: the continuation of this page reads at its version, and a 403 that says the
         * profile does not allow {@code as_of} makes the read again without it, then no page pins
         * (OliviaDB/oliviadb#252). An {@code as_of} the caller set is not dropped.
         */
        private Page<M> readPage(Map<String, String> query, boolean pin, boolean oneState) {
            Map<String, String> sent = Map.copyOf(query);
            try {
                return page(conn.read(path, sent, true), conn::layoutFields, sent, pin, oneState);
            } catch (OliviaDbException refused) {
                if (required || !pin || !sent.containsKey("as_of") || !refused.refusesAsOf()) {
                    throw refused;
                }
                Map<String, String> current = new LinkedHashMap<>(sent);
                current.remove("as_of");
                Map<String, String> unpinned = Map.copyOf(current);
                return page(conn.read(path, unpinned, true), conn::layoutFields, unpinned, false, false);
            }
        }

        /** The page, with what continues it: the same query after its {@code next}, at its version. */
        private Page<M> page(
                JsonNode v,
                Function<String, List<ModelType.Numbered>> layouts,
                Map<String, String> query,
                boolean pin,
                boolean oneState) {
            List<M> nodes = new ArrayList<>();
            for (JsonNode n : v.path("nodes")) {
                nodes.add(decode.apply(n, layouts));
            }
            JsonNode next = v.get("next");
            String cursor = next != null && next.isTextual() ? next.textValue() : null;
            long version = version(v);
            Supplier<Page<M>> more = () -> {
                Map<String, String> following = new LinkedHashMap<>(query);
                following.put("after", cursor);
                if (pin) {
                    following.putIfAbsent("as_of", Long.toUnsignedString(version));
                }
                return readPage(following, pin, oneState && following.containsKey("as_of"));
            };
            return new Page<>(List.copyOf(nodes), cursor, version, more, oneState);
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

        /** Sets the maximum token budget for full-text recall hits. */
        public SearchReq<H> budget(long tokens) {
            body.put("budget", tokens);
            return this;
        }

        /** Sets the maximum number of search hits returned. */
        public SearchReq<H> limit(int n) {
            body.put("limit", n);
            return this;
        }

        @Override
        public List<Scored<H>> send() {
            return scored(conn.search(s.aggregate(), body), conn::layoutFields);
        }

        @Override
        public CompletableFuture<List<Scored<H>>> sendAsync() {
            return Async.compose(
                    conn.searchAsync(s.aggregate(), body.deepCopy()),
                    results -> conn.decodeAsync(layouts -> scored(results, layouts)));
        }

        private List<Scored<H>> scored(
                List<Map.Entry<JsonNode, Double>> results, Function<String, List<ModelType.Numbered>> layouts) {
            List<Scored<H>> out = new ArrayList<>();
            for (Map.Entry<JsonNode, Double> e : results) {
                String t = e.getKey().path("type").asText("");
                ModelType<? extends H> m = s.hits().get(t);
                if (m == null) {
                    throw new DecodeException("a search hit of type " + t + ", which the generated code does not know");
                }
                out.add(new Scored<>(
                        m.decode(e.getKey(), layouts), e.getKey().path("path").asText(""), e.getValue()));
            }
            return out;
        }
    }

    /** The paths' types and texts a watch sends and decodes by. */
    abstract static class Watched<C> {
        final Conn conn;
        final List<CanWatch<C>> paths;
        String from = "now";
        int buffer = NativeClient.CHANGE_CREDIT;
        java.time.Duration poll = ChangeStream.POLL;

        Watched(Conn conn, List<CanWatch<C>> paths) {
            // A level %2A is the key "*" as a literal, which no wildcard grant matches: the
            // server accepts the watch and nothing arrives (OliviaDB/oliviadb#311).
            for (CanWatch<C> p : paths) {
                for (String level : p.path().text().split("/", -1)) {
                    if ("%2A".equals(level)) {
                        throw new IllegalArgumentException("watch " + p.path().text()
                                + ": a level %2A is the key \"*\" as a literal, which matches nothing a wildcard"
                                + " would; name a wildcard with a pattern (Customer.any().accounts().any(); .any() below the root"
                                + " needs code generated by oliviadb codegen 0.5.4 or later)");
                    }
                }
            }
            this.conn = conn;
            this.paths = paths;
        }

        void buffered(int n) {
            if (n < 1) {
                throw new IllegalArgumentException("change buffer must be positive");
            }
            buffer = n;
        }

        ChangeStream<C> open() {
            return new ChangeStream<>(conn, texts(), from, buffer, poll, types());
        }

        Map<String, CanWatch.Decoder<? extends C>> types() {
            Map<String, CanWatch.Decoder<? extends C>> t = new LinkedHashMap<>();
            paths.forEach(p -> t.putAll(p.watchDecoders()));
            return t;
        }

        List<String> texts() {
            return paths.stream().map(p -> p.path().text()).toList();
        }
    }

    /**
     * A watch of the change stream over HTTP ({@link HttpDb#watch}): {@link #stream} delivers the
     * changes as they come, {@link #send} reads one batch. There is no {@code send} over the native
     * protocol ({@link NativeDb#watch}), so a batch over a native connection does not compile.
     */
    public static final class WatchReq<C> extends Watched<C> implements Request<Changes<C>> {
        private Integer limit;

        WatchReq(Conn conn, List<CanWatch<C>> paths) {
            super(conn, paths);
        }

        /**
         * From {@code start}, {@code now} (the default) or a position. A position is exclusive: the
         * stream starts after the change at that position, which is not delivered again, so a consumer
         * that resumes from the position of the last change it handled sees each change once
         * (spec native-protocol.md 4, "Starting a change stream").
         */
        public WatchReq<C> from(String position) {
            this.from = position;
            return this;
        }

        /** The most records a {@link #stream} holds that have not been taken (default 256). */
        public WatchReq<C> buffer(int records) {
            buffered(records);
            return this;
        }

        /** The wait of a {@link #stream} after an empty answer (default 500 ms). */
        public WatchReq<C> poll(java.time.Duration wait) {
            this.poll = wait;
            return this;
        }

        /**
         * The changes as they come, until the stream is closed: the same stream as over the native
         * protocol (spec {@code sdk-dsl.md} 8), here a paged pull of {@code GET /v1/changes} that the
         * server holds nothing for. It returns when the start is fixed.
         */
        public ChangeStream<C> stream() {
            return open();
        }

        /** Sets the maximum number of change events requested per server batch. */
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
            return batch(conn.changes(texts(), from, limit), types(), conn::layoutFields);
        }

        @Override
        public CompletableFuture<Changes<C>> sendAsync() {
            var models = types();
            return Async.compose(
                    conn.changesAsync(texts(), from, limit),
                    v -> conn.decodeAsync(layouts -> batch(v, models, layouts)));
        }

        /**
         * A cold HTTP catch-up publisher. It fetches batches only on demand (default upper bound:
         * 100 per request, configurable with {@link #limit}) and completes at the first empty batch.
         * Use a native watch for a live tail.
         */
        public java.util.concurrent.Flow.Publisher<Change<C>> publisher() {
            int max = limit == null ? 100 : limit;
            if (max < 1 || max > 1000) {
                throw new IllegalArgumentException("change limit must be from 1 to 1000");
            }
            var models = types();
            var watchPaths = texts();
            String start = from;
            return subscriber -> new ChangePages<>(
                            subscriber,
                            start,
                            max,
                            (position, n) -> Async.compose(
                                    conn.changesAsync(watchPaths, position, n),
                                    v -> conn.decodeAsync(layouts -> batch(v, models, layouts))))
                    .subscribe();
        }

        private Changes<C> batch(
                JsonNode v,
                Map<String, CanWatch.Decoder<? extends C>> t,
                Function<String, List<ModelType.Numbered>> layouts) {
            List<Change<C>> out = new ArrayList<>();
            for (JsonNode c : v.path("changes")) {
                out.add(Change.read(c, t, layouts));
            }
            return new Changes<>(List.copyOf(out), v.path("position").asText(""));
        }
    }

    /**
     * A watch of the change stream over the native protocol ({@link NativeDb#watch}, and the version
     * 2 handle's {@code changes} on either transport): {@link #stream} delivers the changes as they
     * come.
     */
    public static final class StreamReq<C> extends Watched<C> {
        StreamReq(Conn conn, List<CanWatch<C>> paths) {
            super(conn, paths);
        }

        /**
         * From {@code start}, {@code now} (the default) or a position. A position is exclusive: the
         * stream starts after the change at that position, which is not delivered again, so a consumer
         * that resumes from the position of the last change it handled sees each change once
         * (spec native-protocol.md 4, "Starting a change stream").
         */
        public StreamReq<C> from(String position) {
            this.from = position;
            return this;
        }

        /** A cold publisher of changes, holding at most {@link NativeClient#CHANGE_CREDIT}. */
        public java.util.concurrent.Flow.Publisher<Change<C>> publisher() {
            return publisher(NativeClient.CHANGE_CREDIT);
        }

        /**
         * Each subscription opens its own stream with the current options and delivers the changes
         * as they are requested; at most {@code capacity} are held. It is the stream of {@link
         * #stream}: it resumes by itself and fails with {@code PositionExpiredException} when the
         * changes after its position are gone. Cancelling never cancels other streams.
         */
        public java.util.concurrent.Flow.Publisher<Change<C>> publisher(int capacity) {
            if (capacity < 1) {
                throw new IllegalArgumentException("change buffer capacity must be positive");
            }
            var models = types();
            var watchPaths = texts();
            String start = from;
            var wait = poll;
            return ChangeTail.publisher(() -> new ChangeStream<>(conn, watchPaths, start, capacity, wait, models));
        }

        /** The most records a {@link #stream} holds that have not been taken (default 256). */
        public StreamReq<C> buffer(int records) {
            buffered(records);
            return this;
        }

        /** Over HTTP, the wait of a {@link #stream} after an empty answer (default 500 ms). */
        public StreamReq<C> poll(java.time.Duration wait) {
            this.poll = wait;
            return this;
        }

        /**
         * The changes as they come, until the stream is closed (spec {@code sdk-dsl.md} 8). It
         * returns when the server has fixed the start.
         */
        public ChangeStream<C> stream() {
            return open();
        }
    }

    /**
     * A change stream, the same over HTTP and the native protocol (spec {@code sdk-dsl.md} 8). The
     * reader's pace is the only flow control: at most {@code buffer} records are held that have not
     * been taken, and none is dropped. It has a {@link #position}, resumes by itself after {@code
     * stream-paused}, a lost connection and a busy or stopping server, and fails with {@link
     * OliviaDbException.PositionExpiredException} when the changes after its position are no longer
     * kept. Read by one thread; {@link #close} may be called by any and ends a waiting {@code
     * hasNext}.
     */
    public static final class ChangeStream<C> implements Iterator<Change<C>>, Iterable<Change<C>>, AutoCloseable {
        static final java.time.Duration POLL = java.time.Duration.ofMillis(500);
        /** Failures in a row, without a record, after which the stream gives up. */
        private static final int RESUME_ATTEMPTS = 5;

        private final Conn conn;
        private final List<String> paths;
        private final int buffer;
        private final java.time.Duration poll;
        private final Map<String, CanWatch.Decoder<? extends C>> types;
        private final Object closing = new Object();
        private volatile boolean closed;
        private volatile NativeClient.Changes nat;
        private final java.util.ArrayDeque<JsonNode> page = new java.util.ArrayDeque<>();
        /** Where the next batch of the HTTP pull starts; null before the first. */
        private String next;

        private final String start;
        private String position;
        private Change<C> pending;
        private int failures;
        /** Opened again after a 401 and nothing read since: another one ends the stream. */
        private boolean renewing;

        ChangeStream(
                Conn conn,
                List<String> paths,
                String from,
                int buffer,
                java.time.Duration poll,
                Map<String, CanWatch.Decoder<? extends C>> types) {
            this.conn = conn;
            this.paths = paths;
            this.buffer = buffer;
            this.poll = poll;
            this.types = types;
            boolean named = !"now".equals(from) && !"start".equals(from);
            this.position = named ? from : null;
            try {
                if (conn.isNative()) {
                    nat = conn.stream(paths, from, buffer);
                    this.start = nat.startPosition().orElse(null);
                } else {
                    next = from;
                    read();
                    this.start = "now".equals(from) ? next : from;
                }
            } catch (OliviaDbException e) {
                throw (RuntimeException) named(e, position);
            }
            if (position == null && !"start".equals(start)) {
                position = start;
            }
        }

        /**
         * The position the stream starts after, as the server fixed it before {@code stream()}
         * returned (OliviaDB/oliviadb#379): a write made after the call is on the stream, and the
         * position is usable as {@code from} of a later stream. Empty over the native protocol
         * against a server older than 0.6 that does not say; a write made right after the call may
         * then fall before the start.
         */
        public java.util.Optional<String> startPosition() {
            return java.util.Optional.ofNullable(start);
        }

        /** Whether the server acknowledged the start ({@link #startPosition()} is present). */
        public boolean startConfirmed() {
            return start != null;
        }

        /**
         * The position after the last change taken (before the first, the start): a stream opened
         * {@code from} it continues with exactly the changes after it.
         */
        public java.util.Optional<String> position() {
            return java.util.Optional.ofNullable(position);
        }

        @Override
        public boolean hasNext() {
            while (pending == null && !closed) {
                try {
                    JsonNode record = record();
                    if (record == null) {
                        close();
                        break;
                    }
                    pending = Change.read(record, types, conn::layoutFields);
                    failures = 0;
                    renewing = false;
                } catch (OliviaDbException | java.io.UncheckedIOException e) {
                    if (!closed) {
                        cutOff(e);
                    }
                }
            }
            return pending != null && !closed;
        }

        /** The open stream is its own iterator; it cannot be traversed a second time. */
        @Override
        public Iterator<Change<C>> iterator() {
            return this;
        }

        /** A sequential view of the remaining changes. Closing the view cancels the watch. */
        public Stream<Change<C>> asStream() {
            return StreamSupport.stream(spliterator(), false).onClose(this::close);
        }

        @Override
        public Change<C> next() {
            if (!hasNext()) {
                throw new java.util.NoSuchElementException();
            }
            Change<C> c = pending;
            pending = null;
            if (c.position() != null && !c.position().isEmpty()) {
                position = c.position();
            }
            return c;
        }

        @Override
        public void close() {
            synchronized (closing) {
                closed = true;
                closing.notifyAll();
            }
            NativeClient.Changes open = nat;
            if (open != null) {
                open.close();
            }
        }

        /** The next record; null when the stream has ended. */
        private JsonNode record() {
            if (conn.isNative()) {
                if (nat == null) {
                    nat = conn.stream(paths, position, buffer);
                    if (closed) {
                        nat.close();
                        return null;
                    }
                }
                return nat.hasNext() ? nat.next().toJson() : null;
            }
            boolean empty = false;
            while (page.isEmpty()) {
                if (empty) {
                    pause(poll.toMillis());
                }
                if (closed) {
                    return null;
                }
                read();
                empty = page.isEmpty();
            }
            return page.removeFirst();
        }

        private void read() {
            JsonNode v = conn.changes(paths, next, Math.min(buffer, 1000));
            if (!v.path("changes").isArray() || !v.path("position").isTextual()) {
                throw new DecodeException("a batch of changes without its changes and position");
            }
            v.path("changes").forEach(page::add);
            next = v.path("position").asText();
        }

        private void pause(long ms) {
            synchronized (closing) {
                long until = System.nanoTime() + ms * 1_000_000;
                long left = ms;
                while (!closed && left > 0) {
                    try {
                        closing.wait(left);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    left = (until - System.nanoTime()) / 1_000_000;
                }
            }
        }

        /**
         * Returns when the stream is to be opened again from its position ({@code stream-paused},
         * {@code busy}, {@code shutting-down} and a lost connection), else ends it with the error.
         */
        private void cutOff(RuntimeException e) {
            boolean lost = e instanceof java.io.UncheckedIOException
                    || e instanceof OliviaDbException.UnavailableException u
                            && (u.retryable() || u instanceof OliviaDbException.ConnectionClosedException);
            // A stream ends with 401 when its token ends (OliviaDB/oliviadb#1153): opened again, once.
            if (!renewing && e instanceof OliviaDbException.AuthenticationException) {
                renewing = true;
                lost = true;
            }
            if (!lost || position == null || failures >= RESUME_ATTEMPTS) {
                close();
                throw (RuntimeException) named(e, position);
            }
            // `stream-paused` names the position after the last record it sent, all of which have been
            // taken: records the caller may not see are passed over.
            if (e instanceof OliviaDbException x && x.problem().path("position").isTextual()) {
                position = x.problem().path("position").asText();
            }
            if (nat != null) {
                nat.close();
                nat = null;
            }
            page.clear();
            next = position;
            failures++;
            pause(50L << failures);
        }

        /** A 410 as {@code PositionExpiredException} with the position (a server older than 0.7 says only {@code gone}). */
        static Throwable named(Throwable e, String position) {
            if (!(e instanceof OliviaDbException.GoneException gone)
                    || e instanceof OliviaDbException.PositionExpiredException) {
                return e;
            }
            com.fasterxml.jackson.databind.node.ObjectNode p =
                    ((com.fasterxml.jackson.databind.node.ObjectNode) gone.problem()).deepCopy();
            p.put("reason", "position-expired");
            if (position != null) {
                p.put("position", position);
            }
            return OliviaDbException.of(410, p);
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

        /** Requests the full subtree under the target node ({@code ?tree=true}). */
        public UntypedGet tree() {
            params.put("tree", "true");
            return this;
        }

        /** Pins the untyped read to snapshot version {@code v}. */
        public UntypedGet asOf(long v) {
            params.put("as_of", Long.toUnsignedString(v));
            return this;
        }

        /** At a time: the newest state at or before that moment (OliviaDB/oliviadb#325). */
        public UntypedGet asOf(java.time.Instant t) {
            params.put("as_of", java.util.Objects.requireNonNull(t, "asOf").toString());
            return this;
        }

        @Override
        public Node send() {
            return Node.of(conn.read(p, params, false));
        }

        @Override
        public CompletableFuture<Node> sendAsync() {
            return Async.map(conn.readAsync(p, Map.copyOf(params), false), Node::of);
        }
    }
}
