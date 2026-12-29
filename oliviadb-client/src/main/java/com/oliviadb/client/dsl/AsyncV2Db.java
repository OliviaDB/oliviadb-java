// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.dsl.V2Db.BatchAnswer;
import com.oliviadb.client.dsl.V2Db.InsertOptions;
import com.oliviadb.client.dsl.V2Db.InsertedRows;
import com.oliviadb.client.dsl.V2Db.Returned;
import com.oliviadb.client.dsl.V2Db.Row;
import com.oliviadb.client.dsl.V2Db.Scored;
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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@link V2Db} for asynchronous code: the same names and arguments, each result a {@link CompletableFuture}
 * (spec {@code sdk-dsl.md} 7). A request runs on a thread of the executor; the functions of {@link
 * #transaction} and {@link #runTxn} run there too.
 *
 * <p><b>Cancellation.</b> A cancelled or timed-out future sends no further request: {@link #insertMany} stops
 * after the transaction in flight and {@link #runTxn} does not run again. A write already sent has an
 * <b>unknown outcome</b>: it may be committed. Under an idempotency key {@link #txnResult} says whether it is,
 * and the same call again cannot write it twice. Only the wait is abandoned: the thread ends the request in
 * flight.
 */
public final class AsyncV2Db {
    private static final ExecutorService WORKERS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "oliviadb-async");
        t.setDaemon(true);
        return t;
    });

    private final V2Db db;
    private final Executor executor;

    /** Over {@code db}'s connection, on the library's own daemon threads. */
    public AsyncV2Db(V2Db db) {
        this(db, WORKERS);
    }

    /** Over {@code db}'s connection, on {@code executor} (virtual threads where many calls wait). */
    public AsyncV2Db(V2Db db, Executor executor) {
        this.db = java.util.Objects.requireNonNull(db);
        this.executor = java.util.Objects.requireNonNull(executor);
    }

    /** The blocking handle. */
    public V2Db blocking() {
        return db;
    }

    private <T> CompletableFuture<T> call(java.util.function.Supplier<T> request) {
        var result = new CompletableFuture<T>();
        executor.execute(() -> {
            if (result.isDone()) {
                return;
            }
            // Done before this thread completes it: the caller no longer waits.
            V2Db.abandoned(result::isDone);
            try {
                result.complete(request.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            } finally {
                V2Db.abandoned(null);
            }
        });
        return result;
    }

    /** {@link V2Db#changes}: the stream's {@code publisher()} delivers the changes as they are asked for. */
    @SafeVarargs
    public final <C> Db.StreamReq<C> changes(CanWatch<C>... paths) {
        return db.changes(paths);
    }

    /** {@link V2Db#all}, an item at a time: {@code next()} completes empty at the end. */
    public <T> Items<T> all(Listing<T, ?, ?> listing) {
        return new Items<>(listing);
    }

    /** What {@link #all} returns; one {@code next()} at a time. */
    public final class Items<T> {
        private final Listing<T, ?, ?> listing;
        private Page<T> page;
        private int at;
        private boolean oneState = true;

        private Items(Listing<T, ?, ?> listing) {
            this.listing = listing;
        }

        /** The next item; empty at the end. A page that cannot be read completes exceptionally. */
        public CompletableFuture<Optional<T>> next() {
            return call(() -> {
                while (page == null || at == page.items().size()) {
                    Optional<Page<T>> following = page == null ? Optional.of(db.list(listing)) : db.next(page);
                    if (following.isEmpty()) {
                        return Optional.empty();
                    }
                    page = following.get();
                    at = 0;
                    oneState &= page.oneState();
                }
                return Optional.of(page.items().get(at++));
            });
        }

        /** Whether everything read so far came from one state. */
        public boolean oneState() {
            return oneState;
        }
    }

    /** {@link V2Db#list}. */
    public <T> CompletableFuture<Page<T>> list(Listing<T, ?, ?> listing) {
        return call(() -> db.list(listing));
    }

    /** {@link V2Db#next}. */
    public <T> CompletableFuture<Optional<Page<T>>> next(Page<T> page) {
        return call(() -> db.next(page));
    }

    /** {@link V2Db#count}. */
    public CompletableFuture<Long> count(Listing<?, ?, ?> listing) {
        return call(() -> db.count(listing));
    }

    /** {@link V2Db#sum}. */
    public <R, S extends Number> CompletableFuture<Optional<S>> sum(Listing<R, ?, ?> listing, SumField<R, ?, S> field) {
        return call(() -> db.sum(listing, field));
    }

    /** {@link V2Db#avg}. */
    public <R> CompletableFuture<Optional<java.math.BigDecimal>> avg(
            Listing<R, ?, ?> listing, SumField<R, ?, ?> field, int scale, java.math.RoundingMode rounding) {
        return call(() -> db.avg(listing, field, scale, rounding));
    }

    /** {@link V2Db#min}. */
    public <R, T> CompletableFuture<Optional<T>> min(Listing<R, ?, ?> listing, OrderField<R, T> field) {
        return call(() -> db.min(listing, field));
    }

    /** {@link V2Db#max}. */
    public <R, T> CompletableFuture<Optional<T>> max(Listing<R, ?, ?> listing, OrderField<R, T> field) {
        return call(() -> db.max(listing, field));
    }

    /** {@link V2Db#groupBy}. */
    public <R> CompletableFuture<List<Group<R, java.math.BigInteger>>> groupBy(
            Listing<R, ?, ?> listing, List<? extends GroupField<R, ?>> keys) {
        return call(() -> db.groupBy(listing, keys));
    }

    /** {@link V2Db#groupBy}. */
    public <R, S extends Number> CompletableFuture<List<Group<R, S>>> groupBy(
            Listing<R, ?, ?> listing, List<? extends GroupField<R, ?>> keys, SumField<R, ?, S> sum) {
        return call(() -> db.groupBy(listing, keys, sum));
    }

    /** {@link V2Db#get}. */
    public <T> CompletableFuture<T> get(Function<JsonNode, T> read, NodeKey... keys) {
        return call(() -> db.get(read, keys));
    }

    /** {@link V2Db#getVersioned}. */
    public <T> CompletableFuture<com.oliviadb.client.v2.Versioned<T>> getVersioned(
            Function<JsonNode, T> read, NodeKey... keys) {
        return call(() -> db.getVersioned(read, keys));
    }

    /** {@link V2Db#getTree}. */
    public <T> CompletableFuture<com.oliviadb.client.v2.Tree<T>> getTree(Function<JsonNode, T> read, NodeKey... keys) {
        return call(() -> db.getTree(read, keys));
    }

    /** {@link V2Db#getTree}. */
    public <T> CompletableFuture<com.oliviadb.client.v2.Tree<T>> getTree(
            Function<JsonNode, T> read, int each, NodeKey... keys) {
        return call(() -> db.getTree(read, each, keys));
    }

    /** {@link V2Db#getTreeAsOf}. */
    public <T> CompletableFuture<com.oliviadb.client.v2.Tree<T>> getTreeAsOf(
            Function<JsonNode, T> read, com.oliviadb.client.v2.Version asOf, NodeKey... keys) {
        return call(() -> db.getTreeAsOf(read, asOf, keys));
    }

    /** {@link V2Db#getAsOf}. */
    public <T> CompletableFuture<T> getAsOf(
            Function<JsonNode, T> read, com.oliviadb.client.v2.Version asOf, NodeKey... keys) {
        return call(() -> db.getAsOf(read, asOf, keys));
    }

    /** {@link V2Db#getAsOf}. */
    public <T> CompletableFuture<T> getAsOf(Function<JsonNode, T> read, java.time.Instant asOf, NodeKey... keys) {
        return call(() -> db.getAsOf(read, asOf, keys));
    }

    /** {@link V2Db#send}. */
    public CompletableFuture<Written> send(Txn txn) {
        return call(() -> db.send(txn));
    }

    /** {@link V2Db#outcome}. */
    public CompletableFuture<JsonNode> outcome(String txnId) {
        return call(() -> db.outcome(txnId));
    }

    /** {@link V2Db#txnResult}. */
    public CompletableFuture<Optional<Written>> txnResult(String key) {
        return call(() -> db.txnResult(key));
    }

    /** {@link V2Db#transaction}. */
    public CompletableFuture<Written> transaction(Consumer<Txn> build) {
        return call(() -> db.transaction(build));
    }

    /** {@link V2Db#runTxn}. */
    public CompletableFuture<Written> runTxn(Consumer<Txn> f) {
        return call(() -> db.runTxn(f));
    }

    /** {@link V2Db#runTxn}. */
    public CompletableFuture<Written> runTxn(Consumer<Txn> f, int retries) {
        return call(() -> db.runTxn(f, retries));
    }

    /** {@link V2Db#insert}. */
    public CompletableFuture<Written> insert(Fields draft, Keys<? extends CanInsert> keys) {
        return call(() -> db.insert(draft, keys));
    }

    /** {@link V2Db#insert}. */
    public <T> CompletableFuture<Returned<T>> insert(
            Fields draft, Keys<? extends CanInsert> keys, Function<JsonNode, T> read) {
        return call(() -> db.insert(draft, keys, read));
    }

    /** {@link V2Db#insertAuto}. */
    public CompletableFuture<Written> insertAuto(
            Fields draft, KeyType<? extends CanInsert> type, List<? extends NodeKey> parents) {
        return call(() -> db.insertAuto(draft, type, parents));
    }

    /** {@link V2Db#insertAuto}. */
    public <T> CompletableFuture<Returned<T>> insertAuto(
            Fields draft,
            KeyType<? extends CanInsert> type,
            List<? extends NodeKey> parents,
            Function<JsonNode, T> read) {
        return call(() -> db.insertAuto(draft, type, parents, read));
    }

    /** {@link V2Db#insertMany}. */
    public CompletableFuture<InsertedRows> insertMany(List<Row> rows) {
        return call(() -> db.insertMany(rows));
    }

    /** {@link V2Db#insertMany}. */
    public CompletableFuture<InsertedRows> insertMany(List<Row> rows, InsertOptions options) {
        return call(() -> db.insertMany(rows, options));
    }

    /** {@link V2Db#insertManyAuto}. */
    public CompletableFuture<InsertedRows> insertManyAuto(
            List<? extends Fields> drafts, KeyType<? extends CanInsert> type, List<? extends NodeKey> parents) {
        return call(() -> db.insertManyAuto(drafts, type, parents));
    }

    /** {@link V2Db#insertManyAuto}. */
    public CompletableFuture<InsertedRows> insertManyAuto(
            List<? extends Fields> drafts,
            KeyType<? extends CanInsert> type,
            List<? extends NodeKey> parents,
            InsertOptions options) {
        return call(() -> db.insertManyAuto(drafts, type, parents, options));
    }

    /** {@link V2Db#put}. */
    public CompletableFuture<Written> put(Fields draft, Keys<? extends CanPut> keys, Guards g) {
        return call(() -> db.put(draft, keys, g));
    }

    /** {@link V2Db#put}. */
    public <T> CompletableFuture<Returned<T>> put(
            Fields draft, Keys<? extends CanPut> keys, Guards g, Function<JsonNode, T> read) {
        return call(() -> db.put(draft, keys, g, read));
    }

    /** {@link V2Db#update}. */
    public CompletableFuture<Written> update(Fields patch, Keys<? extends CanUpdate> keys, Guards g) {
        return call(() -> db.update(patch, keys, g));
    }

    /** {@link V2Db#update}. */
    public <T> CompletableFuture<Returned<T>> update(
            Fields patch, Keys<? extends CanUpdate> keys, Guards g, Function<JsonNode, T> read) {
        return call(() -> db.update(patch, keys, g, read));
    }

    /** {@link V2Db#delete}. */
    public CompletableFuture<Written> delete(Keys<? extends CanDelete> keys, Guards g) {
        return call(() -> db.delete(keys, g));
    }

    /** {@link V2Db#include}. */
    public <T, R> CompletableFuture<com.oliviadb.client.v2.Included<T, R>> include(
            Page<T> page, com.oliviadb.client.v2.Include<T, R> include) {
        return call(() -> db.include(page, include));
    }

    /** {@link V2Db#getMany}. */
    public <T> CompletableFuture<BatchAnswer<T>> getMany(Function<JsonNode, T> read, List<List<NodeKey>> nodes) {
        return call(() -> db.getMany(read, nodes));
    }

    /** {@link V2Db#lookup}. */
    public <T> CompletableFuture<List<Find.Hit<T>>> lookup(Function<JsonNode, T> read, String index, String... key) {
        return call(() -> db.lookup(read, index, key));
    }

    /** {@link V2Db#search}. */
    public <T> CompletableFuture<List<Scored<T>>> search(
            Function<JsonNode, T> read, String aggregate, String query, Integer limit, Integer budget) {
        return call(() -> db.search(read, aggregate, query, limit, budget));
    }

    /** {@link V2Db#vectorSearch}. */
    public <T> CompletableFuture<List<Scored<T>>> vectorSearch(
            Function<JsonNode, T> read, String index, String query, Integer limit) {
        return call(() -> db.vectorSearch(read, index, query, limit));
    }

    /** {@link V2Db#vectorSearch}. */
    public <T> CompletableFuture<List<Scored<T>>> vectorSearch(
            Function<JsonNode, T> read, String index, float[] vector, Integer limit) {
        return call(() -> db.vectorSearch(read, index, vector, limit));
    }

    /** {@link V2Db#find}. */
    public <T> CompletableFuture<Find.Answer<T>> find(Find<T> f, Integer limit, String after) {
        return call(() -> db.find(f, limit, after));
    }
}
