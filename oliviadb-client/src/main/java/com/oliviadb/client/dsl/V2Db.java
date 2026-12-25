// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.v2.CanDelete;
import com.oliviadb.client.v2.CanInsert;
import com.oliviadb.client.v2.CanPut;
import com.oliviadb.client.v2.CanUpdate;
import com.oliviadb.client.v2.Fields;
import com.oliviadb.client.v2.Find;
import com.oliviadb.client.v2.Group;
import com.oliviadb.client.v2.GroupField;
import com.oliviadb.client.v2.Guards;
import com.oliviadb.client.v2.KeyType;
import com.oliviadb.client.v2.Keys;
import com.oliviadb.client.v2.Listing;
import com.oliviadb.client.v2.NodeKey;
import com.oliviadb.client.v2.OrderField;
import com.oliviadb.client.v2.Page;
import com.oliviadb.client.v2.SumField;
import com.oliviadb.client.v2.Txn;
import com.oliviadb.client.v2.Written;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The database handle of {@code --api 2} code (OliviaDB/oliviadb#565): sends generated keys, drafts, patches and
 * finds. Every write is one operation of {@code POST /v1/txn} (spec {@code native-protocol.md} 4.11), so conditions,
 * {@code returning} and the idempotency key are the same on a single write and in a transaction. A node is named by
 * the keys of its levels, root first.
 */
public final class V2Db {
    /**
     * One path of {@link #getMany}: the node, or this path's own refusal (403 not granted, 404 not there).
     *
     * @param path the path asked for
     * @param value the node; null when refused
     * @param error the refusal; null when read
     * @param <T> the read type
     */
    public record BatchItem<T>(String path, T value, OliviaDbException error) {}

    /**
     * The answer of {@link #getMany}: one item per path, in the order asked, read at one version.
     *
     * @param items the items
     * @param version the version read
     * @param <T> the read type
     */
    public record BatchAnswer<T>(List<BatchItem<T>> items, com.oliviadb.client.v2.Version version) {}

    /**
     * One hit of a search, the best first.
     *
     * @param score its score
     * @param value the node
     * @param <T> the read type
     */
    public record Scored<T>(double score, T value) {}

    private final Conn conn;

    /**
     * One page of a listing (the generated {@code list...} methods).
     *
     * @param listing the listing
     * @param <T> the item type
     * @return the page
     */
    public <T> Page<T> list(Listing<T, ?, ?> listing) {
        return listing.read(reader);
    }

    /**
     * The page after {@code page}, or nothing after the last.
     *
     * @param page a page
     * @param <T> the item type
     * @return the next page
     */
    public <T> Optional<Page<T>> next(Page<T> page) {
        return page.cursor() == null
                ? Optional.empty()
                : Optional.of(list(page.listing().after(page.cursor())));
    }

    /**
     * Every item of the listing, a page at a time, to the end; a page that cannot be read throws.
     *
     * @param listing the listing
     * @param <T> the item type
     * @return the items, read as they are iterated; {@code oneState()} says whether they were one state
     */
    public <T> Walk<T> all(Listing<T, ?, ?> listing) {
        boolean[] one = {true};
        Iterable<T> items = () -> {
            one[0] = true;
            return Stream.iterate(Optional.of(list(listing)), Optional::isPresent, p -> next(p.get()))
                    .flatMap(p -> {
                        one[0] &= p.get().oneState();
                        return p.get().items().stream();
                    })
                    .iterator();
        };
        return new Walk<>() {
            @Override
            public java.util.Iterator<T> iterator() {
                return items.iterator();
            }

            @Override
            public boolean oneState() {
                return one[0];
            }
        };
    }

    /**
     * How many items the listing has (spec {@code sdk-dsl.md} 3.5).
     *
     * @param listing the listing
     * @return the count
     */
    public long count(Listing<?, ?, ?> listing) {
        return listing.count(reader);
    }

    /**
     * The exact sum of an integer or decimal field.
     *
     * @param listing the listing
     * @param field the field
     * @param <R> the read type
     * @param <S> the sum's type
     * @return the sum; empty for no value
     */
    public <R, S extends Number> Optional<S> sum(Listing<R, ?, ?> listing, SumField<R, ?, S> field) {
        return listing.sum(reader, field);
    }

    /**
     * The sum divided by the number of values, at {@code scale} places.
     *
     * @param listing the listing
     * @param field the field
     * @param scale the places of the result
     * @param rounding how it is rounded; {@code UNNECESSARY} refuses a quotient that does not end there
     * @param <R> the read type
     * @return the average; empty for no value
     */
    public <R> Optional<java.math.BigDecimal> avg(
            Listing<R, ?, ?> listing, SumField<R, ?, ?> field, int scale, java.math.RoundingMode rounding) {
        return listing.avg(reader, field, scale, rounding);
    }

    /**
     * The least value of a field.
     *
     * @param listing the listing
     * @param field the field
     * @param <R> the read type
     * @param <T> the field's type
     * @return the value; empty for none
     */
    public <R, T> Optional<T> min(Listing<R, ?, ?> listing, OrderField<R, T> field) {
        return listing.extreme(reader, "min", field);
    }

    /**
     * The greatest value of a field.
     *
     * @param listing the listing
     * @param field the field
     * @param <R> the read type
     * @param <T> the field's type
     * @return the value; empty for none
     */
    public <R, T> Optional<T> max(Listing<R, ?, ?> listing, OrderField<R, T> field) {
        return listing.extreme(reader, "max", field);
    }

    /**
     * One group per distinct value of one to four keys (fields, or {@code year}, {@code month}, {@code day} of one),
     * with its count.
     *
     * @param listing the listing
     * @param keys the keys
     * @param <R> the read type
     * @return the groups, in the order the server gave them first
     */
    public <R> List<Group<R, java.math.BigInteger>> groupBy(
            Listing<R, ?, ?> listing, List<? extends GroupField<R, ?>> keys) {
        return listing.<R, java.math.BigInteger>groups(reader, keys, null);
    }

    /**
     * {@link #groupBy} with the exact sum of a field in each group.
     *
     * @param listing the listing
     * @param keys the keys
     * @param sum the field summed
     * @param <R> the read type
     * @param <S> the sum's type
     * @return the groups
     */
    public <R, S extends Number> List<Group<R, S>> groupBy(
            Listing<R, ?, ?> listing, List<? extends GroupField<R, ?>> keys, SumField<R, ?, S> sum) {
        return listing.groups(reader, keys, sum);
    }

    private final Listing.Reader reader = new Listing.Reader() {
        @Override
        public JsonNode list(String path, Map<String, String> params) {
            return conn.read(Path.of(path), params, true);
        }

        @Override
        public JsonNode total(String path, Map<String, String> params) {
            return conn.count(false, path, params);
        }

        @Override
        public Listing.Hits lookup(String index, Map<String, String> params) {
            var page = conn.lookupPage(index, params);
            var hits = page.hits().stream()
                    .map(h -> new Find.Hit<>(h.path(), h.record(), h.root()))
                    .toList();
            return new Listing.Hits(hits, page.next(), page.version());
        }
    };

    /**
     * The changes under the watched path: {@code db.changes(path).from(position).stream()}, the same
     * stream over either transport (spec {@code sdk-dsl.md} 8).
     */
    @SafeVarargs
    public final <C> Db.StreamReq<C> changes(CanWatch<C>... paths) {
        return new Db.StreamReq<>(conn, List.of(paths));
    }

    /**
     * Over the HTTP client.
     *
     * @param client the client
     */
    public V2Db(OliviaDbClient client) {
        this.conn = new Conn((JsonTransport) client);
    }

    /**
     * Over any transport of the network API's routes (such as the embedded engine).
     *
     * @param transport the transport
     */
    public V2Db(JsonTransport transport) {
        this.conn = new Conn(transport);
    }

    /**
     * Over a native connection or pool.
     *
     * @param client the connection
     */
    public V2Db(NativeTransport client) {
        this.conn = new Conn(client);
    }

    /**
     * The node the keys name, as the generated read function builds it.
     *
     * @param read the generated read ({@code Account::fromWire})
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node
     */
    public <T> T get(Function<JsonNode, T> read, NodeKey... keys) {
        return read.apply(conn.read(Path.of(NodeKey.path(List.of(keys))), Map.of(), false));
    }

    /**
     * {@link #get} and the version the node was read at: {@code ifVersion} of a later write refuses it (412) when
     * the node changed since (spec native-protocol.md 4.11).
     *
     * @param read the generated read
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node and its version
     */
    public <T> com.oliviadb.client.v2.Versioned<T> getVersioned(Function<JsonNode, T> read, NodeKey... keys) {
        JsonNode v = conn.read(Path.of(NodeKey.path(List.of(keys))), Map.of(), false);
        return new com.oliviadb.client.v2.Versioned<>(
                read.apply(v), com.oliviadb.client.v2.Version.member(v, "version"));
    }

    /**
     * The node the keys name with what is under it, as the generated subtree record holds it, from one state
     * ({@code ?tree=true}; the profile must {@code get} the node's {@code **}).
     *
     * @param read the generated subtree's read
     * @param keys the keys of the levels, root first
     * @param <T> the subtree type
     * @return the tree
     */
    public <T> com.oliviadb.client.v2.Tree<T> getTree(Function<JsonNode, T> read, NodeKey... keys) {
        return tree(read, Map.of(), keys);
    }

    /**
     * {@link #getTree(Function, NodeKey...)} that keeps the first {@code each} children of every listing under the
     * node; what is left out is in {@code Tree.cuts} ({@code Tree.rest}).
     *
     * @param read the generated subtree's read
     * @param each the most children of one listing
     * @param keys the keys of the levels, root first
     * @param <T> the subtree type
     * @return the tree
     */
    public <T> com.oliviadb.client.v2.Tree<T> getTree(Function<JsonNode, T> read, int each, NodeKey... keys) {
        return tree(read, Map.of("each", Integer.toString(each)), keys);
    }

    /**
     * {@link #getTree(Function, NodeKey...)} of the state at a version.
     *
     * @param read the generated subtree's read
     * @param asOf the version
     * @param keys the keys of the levels, root first
     * @param <T> the subtree type
     * @return the tree as it was
     */
    public <T> com.oliviadb.client.v2.Tree<T> getTreeAsOf(
            Function<JsonNode, T> read, com.oliviadb.client.v2.Version asOf, NodeKey... keys) {
        return tree(read, Map.of("as_of", asOf.toString()), keys);
    }

    private <T> com.oliviadb.client.v2.Tree<T> tree(
            Function<JsonNode, T> read, Map<String, String> options, NodeKey... keys) {
        var params = new java.util.LinkedHashMap<String, String>(options);
        params.put("tree", "true");
        JsonNode v = conn.read(Path.of(NodeKey.path(List.of(keys))), params, false);
        var cuts = new java.util.LinkedHashMap<String, String>();
        v.path("next").properties().forEach(e -> {
            if (e.getValue().isTextual()) {
                cuts.put(e.getKey(), e.getValue().textValue());
            }
        });
        return new com.oliviadb.client.v2.Tree<>(
                read.apply(v),
                com.oliviadb.client.v2.Version.member(v, "version"),
                java.util.Collections.unmodifiableMap(cuts));
    }

    /**
     * {@link #get} of the state at a version ({@code written.version()}; spec native-protocol.md 4.10; the profile
     * must say {@code as_of allowed}; OliviaDB/oliviadb#325).
     *
     * @param read the generated read
     * @param asOf the version
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node as it was
     */
    public <T> T getAsOf(Function<JsonNode, T> read, com.oliviadb.client.v2.Version asOf, NodeKey... keys) {
        return read.apply(asOf(asOf.toString(), keys));
    }

    /**
     * {@link #get} of the state at a moment: the newest state at or before it.
     *
     * @param read the generated read
     * @param asOf the moment
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node as it was
     */
    public <T> T getAsOf(Function<JsonNode, T> read, java.time.Instant asOf, NodeKey... keys) {
        return read.apply(asOf(asOf.toString(), keys));
    }

    private JsonNode asOf(String asOf, NodeKey[] keys) {
        return conn.read(Path.of(NodeKey.path(List.of(keys))), Map.of("as_of", asOf), false);
    }

    /**
     * Commit the operations of {@code txn} as one transaction.
     *
     * @param txn the operations
     * @return the answer
     */
    public Written send(Txn txn) {
        if (txn.ops().isEmpty()) {
            throw new com.oliviadb.client.v2.WireException("a transaction has no operation to send");
        }
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        var ops = body.putArray("ops");
        txn.ops().forEach(ops::add);
        if (txn.idempotencyKey() != null) {
            body.put("idempotency_key", txn.idempotencyKey());
        }
        if (txn.txnId() != null) {
            body.put("txn_id", txn.txnId());
        }
        try {
            return Written.fromWire(conn.txn(body));
        } catch (OliviaDbException.ConditionFailedException e) {
            JsonNode p = e.problem();
            JsonNode op = body.path("ops").path(p.path("op_index").asInt(-1));
            JsonNode sent =
                    op.path(p.path("phase").asText("")).path(p.path("condition").asInt(-1));
            if (!sent.isMissingNode()) {
                e.failedCondition(sent);
            }
            throw e;
        }
    }

    /**
     * What became of the write with this transaction handle: {@code state} {@code committed}, {@code
     * refused} or {@code never}. {@code never} closes the handle. A retryable conflict ({@code in-progress}),
     * a 503 or a 504 is no outcome: ask again.
     *
     * @param txnId the handle
     * @return the answer
     */
    public JsonNode outcome(String txnId) {
        return conn.txn(
                JsonNodeFactory.instance.objectNode().put("lookup", true).put("txn_id", txnId));
    }

    /**
     * The stored result of the transaction sent under the idempotency key {@code key}, without writing (spec
     * {@code schema.md} 6.4). Ask before building a transaction from data you read. Needs a server of 0.7 or
     * later: an older one is {@link OliviaDbException.NotSupportedException}; 409 {@code in-progress}
     * (retryable) while a transaction with the key is running.
     *
     * @param key the idempotency key, 1 to 255 characters
     * @return the result, with {@code replayed} true; empty when no request with the key has committed, so
     *     sending it is safe
     */
    public Optional<Written> txnResult(String key) {
        com.oliviadb.client.dsl.Txn.checkKey(key);
        var body = JsonNodeFactory.instance
                .objectNode()
                .put("idempotency_key", key)
                .put("lookup", true);
        try {
            return Optional.of(Written.fromWire(conn.txn(body)));
        } catch (OliviaDbException.NotFoundException e) {
            return Optional.empty();
        } catch (OliviaDbException.InvalidRequestException e) {
            throw Db.lookupRefused(e);
        }
    }

    /**
     * {@code build} collects operations on a new {@link Txn}; they are sent once, as one transaction.
     *
     * @param build collects the operations
     * @return the answer
     */
    public Written transaction(Consumer<Txn> build) {
        Txn t = new Txn(reader(), 1);
        build.accept(t);
        return send(t);
    }

    /**
     * {@link #transaction} that runs {@code f} again after a 412 for a version this run read itself ({@code
     * t.read}, {@code t.updateChecked}, or {@code t.peek} with its version given to {@code t.unchangedSince}),
     * at most three times. A stale version the caller gave, or one read outside {@code t}, and a failed {@code
     * check} or condition are thrown at once.
     *
     * <p><b>{@code f} may run more than once</b>, each time with a new {@link Txn} ({@code t.attempt()} is the
     * number of the run): it must not do anything that cannot be repeated.
     *
     * @param f collects the operations
     * @return the answer
     */
    public Written runTxn(Consumer<Txn> f) {
        return runTxn(f, Db.TXN_RETRIES);
    }

    /**
     * {@link #runTxn(Consumer)} with {@code retries} further runs (0: one run). A transaction with a {@code
     * txnId} runs once: a handle names one request.
     *
     * @param f collects the operations
     * @param retries the most further runs
     * @return the answer
     */
    public Written runTxn(Consumer<Txn> f, int retries) {
        if (retries < 0) {
            throw new IllegalArgumentException("runTxn: retries must be 0 or more");
        }
        List<ObjectNode> refused = null;
        OliviaDbException refusal = null;
        for (int attempt = 1; ; attempt++) {
            Txn t = new Txn(reader(), attempt);
            f.accept(t);
            if (refused != null && t.ops().equals(refused)) {
                // The refused request again: it cannot succeed.
                throw refusal;
            }
            try {
                return send(t);
            } catch (OliviaDbException e) {
                if (attempt > retries
                        || t.txnId() != null
                        || e.status() != 412
                        || e instanceof OliviaDbException.ConditionFailedException
                        || e.problem().has("field")
                        || !t.mayRunAgain(e.opIndex())) {
                    throw e;
                }
                refused = new java.util.ArrayList<>(t.ops());
                refusal = e;
            }
            try {
                Thread.sleep(Db.retryDelay(attempt));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting to retry the transaction", interrupted);
            }
        }
    }

    private com.oliviadb.client.v2.TxnReader reader() {
        return new com.oliviadb.client.v2.TxnReader() {
            @Override
            public <T> com.oliviadb.client.v2.Versioned<T> getVersioned(Function<JsonNode, T> read, NodeKey... keys) {
                return V2Db.this.getVersioned(read, keys);
            }
        };
    }

    /**
     * One insert of {@code draft} at the node the keys name.
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @return the answer
     */
    public Written insert(Fields draft, Keys<? extends CanInsert> keys) {
        return transaction(t -> t.insert(draft, keys));
    }

    /**
     * One insert whose node comes back as the type {@code read} builds.
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param read the generated read function
     * @param <T> the read type
     * @return the answer and the node
     */
    public <T> Returned<T> insert(Fields draft, Keys<? extends CanInsert> keys, Function<JsonNode, T> read) {
        var h = new java.util.concurrent.atomic.AtomicReference<Written.Handle<T>>();
        Written w = transaction(t -> h.set(t.insert(draft, keys, read)));
        return new Returned<>(w, w.get(h.get()));
    }

    /**
     * One insert of a node whose last key part the server assigns ({@code auto per_parent}); the new node's path is
     * {@code written.results().get(0).path()}.
     *
     * @param draft the generated draft
     * @param type the generated key's type ({@code AccountKey.TYPE})
     * @param parents the keys of the levels above, root first
     * @return the answer
     */
    public Written insertAuto(Fields draft, KeyType<? extends CanInsert> type, List<? extends NodeKey> parents) {
        return transaction(t -> t.insertAuto(draft, type, parents));
    }

    /**
     * {@link #insertAuto} with the node as the type {@code read} builds; its key comes from the answer's path.
     *
     * @param draft the generated draft
     * @param type the generated key's type
     * @param parents the keys of the levels above, root first
     * @param read the generated read function
     * @param <T> the read type
     * @return the answer and the node
     */
    public <T> Returned<T> insertAuto(
            Fields draft,
            KeyType<? extends CanInsert> type,
            List<? extends NodeKey> parents,
            Function<JsonNode, T> read) {
        var h = new java.util.concurrent.atomic.AtomicReference<Written.Handle<T>>();
        Written w = transaction(t -> h.set(t.insertAuto(draft, type, parents, read)));
        return new Returned<>(w, w.get(h.get()));
    }

    /**
     * One {@code put} (see {@link Txn#put}).
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @return the answer
     */
    public Written put(Fields draft, Keys<? extends CanPut> keys, Guards g) {
        return transaction(t -> t.put(draft, keys, g));
    }

    /**
     * One {@code put} whose node comes back as the type {@code read} builds.
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @param read the generated read function
     * @param <T> the read type
     * @return the answer and the node
     */
    public <T> Returned<T> put(Fields draft, Keys<? extends CanPut> keys, Guards g, Function<JsonNode, T> read) {
        var h = new java.util.concurrent.atomic.AtomicReference<Written.Handle<T>>();
        Written w = transaction(t -> h.set(t.put(draft, keys, g, read)));
        return new Returned<>(w, w.get(h.get()));
    }

    /**
     * One update with conditions.
     *
     * @param patch the generated patch
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @return the answer
     */
    public Written update(Fields patch, Keys<? extends CanUpdate> keys, Guards g) {
        return transaction(t -> t.update(patch, keys, g));
    }

    /**
     * An answer with the node as the generated read type.
     *
     * @param written the answer
     * @param value the node after the update
     * @param <T> the read type
     */
    public record Returned<T>(Written written, T value) {}

    /**
     * One update whose node comes back as the type {@code read} builds.
     *
     * @param patch the generated patch
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @param read the generated read function
     * @param <T> the read type
     * @return the answer and the node
     */
    public <T> Returned<T> update(Fields patch, Keys<? extends CanUpdate> keys, Guards g, Function<JsonNode, T> read) {
        var h = new java.util.concurrent.atomic.AtomicReference<Written.Handle<T>>();
        Written w = transaction(t -> h.set(t.update(patch, keys, g, read)));
        return new Returned<>(w, w.get(h.get()));
    }

    /**
     * One delete.
     *
     * @param keys the keys of the levels, root first
     * @param g the conditions ({@code where}, {@code ifVersion}, {@code ifExists})
     * @return the answer
     */
    public Written delete(Keys<? extends CanDelete> keys, Guards g) {
        return transaction(t -> t.delete(keys, g));
    }

    /**
     * The nodes the field of {@code include} names in the items of {@code page}, each read once
     * ({@code POST /v1/aggregates:batchGet}, 100 in a request), at the page's version when the profile says
     * {@code as_of allowed} (spec sdk-dsl 3.7).
     *
     * @param page the page
     * @param include a generated {@code ...Include}
     * @param <T> the item type
     * @param <R> the target's read type
     * @return the page with its targets
     */
    public <T, R> com.oliviadb.client.v2.Included<T, R> include(
            Page<T> page, com.oliviadb.client.v2.Include<T, R> include) {
        return include.read(page, conn::batchGet);
    }

    /**
     * Several nodes in one request and one snapshot ({@code POST /v1/aggregates:batchGet}), at most 100: each node
     * is named by its keys, and one that is not there or not granted fails alone.
     *
     * @param read the generated read
     * @param nodes the keys of each node's levels, root first
     * @param <T> the read type
     * @return one item per node, in order
     */
    public <T> BatchAnswer<T> getMany(Function<JsonNode, T> read, List<List<NodeKey>> nodes) {
        List<String> paths = nodes.stream().map(NodeKey::path).toList();
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        paths.forEach(body.putArray("paths")::add);
        JsonNode v = conn.batchGet(body);
        JsonNode results = v.path("results");
        if (!results.isArray() || results.size() != paths.size()) {
            throw new DecodeException("batchGet: " + v + " for " + paths.size() + " paths");
        }
        List<BatchItem<T>> items = new java.util.ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            JsonNode r = results.get(i);
            int status = r.path("status").asInt();
            items.add(
                    status == 200
                            ? new BatchItem<>(paths.get(i), read.apply(r.path("node")), null)
                            : new BatchItem<>(paths.get(i), null, OliviaDbException.of(status, r.path("error"))));
        }
        return new BatchAnswer<>(items, com.oliviadb.client.v2.Version.member(v, "version"));
    }

    /**
     * Every hit of an index's key ({@code GET /v1/lookup/{index}}; the pages are followed to the end). {@link #find}
     * asks by the fields and lets the server choose the index.
     *
     * @param read the generated read of the record's root
     * @param index the index
     * @param key the text of each key value, not encoded
     * @param <T> the read type
     * @return the hits
     */
    public <T> List<Find.Hit<T>> lookup(Function<JsonNode, T> read, String index, String... key) {
        String encoded = java.util.Arrays.stream(key)
                .map(com.oliviadb.client.v2.KeyText::encodePart)
                .collect(java.util.stream.Collectors.joining(","));
        return conn.lookup(index, encoded).stream()
                .map(h -> new Find.Hit<>(h.path(), h.record(), h.root() == null ? null : read.apply(h.root())))
                .toList();
    }

    /**
     * Ranked text search over an aggregate ({@code POST /v1/search/{aggregate}}).
     *
     * @param read the generated read
     * @param aggregate the aggregate
     * @param query the words
     * @param limit at most so many roots; null: the server's default
     * @param budget within so many tokens; null: the grant's
     * @param <T> the read type
     * @return the hits, the best first
     */
    public <T> List<Scored<T>> search(
            Function<JsonNode, T> read, String aggregate, String query, Integer limit, Integer budget) {
        ObjectNode body = JsonNodeFactory.instance.objectNode().put("query", query);
        if (limit != null) {
            body.put("limit", limit.intValue());
        }
        if (budget != null) {
            body.put("budget", budget.intValue());
        }
        return conn.search(aggregate, body).stream()
                .map(h -> new Scored<>(h.getValue(), read.apply(h.getKey())))
                .toList();
    }

    /**
     * The nodes of a vector index nearest to a text ({@code POST /v1/vector-search/{index}}), which the server
     * embeds with the index's model.
     *
     * @param read the generated read
     * @param index the vector index
     * @param query the text
     * @param limit at most so many; null: the server's default (10)
     * @param <T> the read type
     * @return the hits, the nearest first
     */
    public <T> List<Scored<T>> vectorSearch(Function<JsonNode, T> read, String index, String query, Integer limit) {
        return nearest(read, index, JsonNodeFactory.instance.objectNode().put("query", query), limit);
    }

    /**
     * {@link #vectorSearch(Function, String, String, Integer)} near a vector.
     *
     * @param read the generated read
     * @param index the vector index
     * @param vector the vector, of the model's dimensions
     * @param limit at most so many; null: the server's default (10)
     * @param <T> the read type
     * @return the hits, the nearest first
     */
    public <T> List<Scored<T>> vectorSearch(Function<JsonNode, T> read, String index, float[] vector, Integer limit) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        var a = body.putArray("vector");
        for (float x : vector) {
            a.add(x);
        }
        return nearest(read, index, body, limit);
    }

    private <T> List<Scored<T>> nearest(Function<JsonNode, T> read, String index, ObjectNode body, Integer limit) {
        if (limit != null) {
            body.put("limit", limit.intValue());
        }
        JsonNode results = conn.vectorSearch(index, body).path("results");
        if (!results.isArray()) {
            throw new DecodeException("vector search: no results");
        }
        List<Scored<T>> out = new java.util.ArrayList<>();
        results.forEach(h -> out.add(new Scored<>(h.path("score").asDouble(), read.apply(h))));
        return out;
    }

    /**
     * One page of a find ({@code GET /v1/find/{type}}).
     *
     * @param f the question
     * @param limit the page size, or null
     * @param after the {@code next} of the page before, or null
     * @param <T> the root's model
     * @return the answer
     */
    public <T> Find.Answer<T> find(Find<T> f, Integer limit, String after) {
        Map<String, String> params = new LinkedHashMap<>();
        if (limit != null) {
            params.put("limit", String.valueOf(limit));
        }
        if (after != null) {
            params.put("after", after);
        }
        return f.answer(conn.find(f.typePath(), f.by(), f.key(), params));
    }
}
