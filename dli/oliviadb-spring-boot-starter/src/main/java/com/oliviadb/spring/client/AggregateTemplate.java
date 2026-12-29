// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.AddedField;
import com.oliviadb.client.dsl.Bound;
import com.oliviadb.client.dsl.CanCheck;
import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CanTree;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Txn;
import com.oliviadb.client.dsl.Versioned;
import com.oliviadb.client.dsl.Where;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The typed client's operations for Spring code: writes join the thread's transaction ({@link
 * AggregateTransactionManager}, {@code @Transactional}) and are sent at its commit, or are sent at
 * once outside one; reads are made at the {@link AsOf} version of the call when there is one.
 * The paths are the generated code's ({@code Shelf.key("s1")}, {@code Shelf.all()}), so an
 * operation the profile does not grant does not compile.
 *
 * @param <D> the generated {@code Db} (or {@link Db})
 */
public class AggregateTemplate<D extends Db> {
    private final D db;

    /** Creates an aggregate template wrapping the typed {@code db} facade. */
    public AggregateTemplate(D db) {
        this.db = db;
    }

    /** The {@code Db} itself, for what this template does not cover (lookups, search, watch). */
    public D db() {
        return db;
    }

    private Txn txn() {
        Txn t = AggregateTransactionManager.current(db);
        if (t != null && AggregateTransactionManager.readOnly(db)) {
            throw new IllegalStateException("a write in a read-only transaction");
        }
        if (t == null && TransactionSynchronizationManager.isActualTransactionActive()) {
            // Another manager's transaction (the DL/I one): sent now, the write would not roll
            // back with it.
            throw new IllegalStateException("a write of the typed client inside a transaction of another transaction "
                    + "manager: use @Transactional(\"aggregateTransactionManager\")");
        }
        return t;
    }

    /**
     * A read inside a transaction of a path the transaction has written already would not see the
     * write (the operations are sent at the commit): refused, not answered with what is stored.
     */
    private void refuseReadOfOwnWrite(String path) {
        if (AsOfInterceptor.version() != null) {
            return;
        }
        String w = AggregateTransactionManager.overlapsWrite(db, path);
        if (w != null) {
            throw new IllegalStateException("read of " + path + " after a write of " + w + " in the same transaction: "
                    + "the transaction is sent at its commit, so the read would not see the write; "
                    + "read before the write, or after the commit");
        }
    }

    /** A call of the server, with its refusals as Spring's data access exceptions. */
    private static <T> T translated(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (OliviaDbException e) {
            throw AggregateExceptionTranslator.translate(e, null);
        }
    }

    /** As {@link #translated} for a call that answers nothing. */
    private static void translatedRun(Runnable call) {
        translated(() -> {
            call.run();
            return null;
        });
    }

    /** A node; a {@link org.springframework.dao.DataRetrievalFailureException} (404) when there is none. */
    public <M, P extends CanGet & NodePath<M>> M get(P p) {
        return getVersioned(p).model();
    }

    /** A node with the version it was read at (for {@code unchangedSince}). */
    public <M, P extends CanGet & NodePath<M>> Versioned<M> getVersioned(P p) {
        return translated(() -> rawGetVersioned(p));
    }

    private <M, P extends CanGet & NodePath<M>> Versioned<M> rawGetVersioned(P p) {
        refuseReadOfOwnWrite(p.path().text());
        Db.Get<M> g = db.get(p);
        Long v = AsOfInterceptor.version();
        return (v == null ? g : g.asOf(v)).sendVersioned();
    }

    /**
     * Up to 100 nodes of one type in one request and one snapshot ({@link Db#getAll}), at the
     * version a scoped as-of read sets. A node that is not there is an item with a 404 error.
     */
    public <M, P extends CanGet & NodePath<M>> com.oliviadb.client.dsl.Batch<M> getAll(
            java.util.Collection<? extends P> paths) {
        return translated(() -> {
            Db.BatchGet<M> g = db.getAll(paths);
            Long v = AsOfInterceptor.version();
            return (v == null ? g : g.asOf(v)).send();
        });
    }

    /** A node, or empty when there is none (404). */
    public <M, P extends CanGet & NodePath<M>> Optional<M> find(P p) {
        try {
            return Optional.of(rawGetVersioned(p).model());
        } catch (OliviaDbException e) {
            if (e.status() == 404) {
                return Optional.empty();
            }
            throw AggregateExceptionTranslator.translate(e, null);
        }
    }

    /** A node with its subtree (the aggregate when {@code p} is a root). */
    public <M, P extends CanTree & NodePath<M>> M tree(P p) {
        return translated(() -> {
            refuseReadOfOwnWrite(p.path().text());
            Db.TreeGet<M> g = db.get(p).tree();
            Long v = AsOfInterceptor.version();
            return (v == null ? g : g.asOf(v)).send();
        });
    }

    /** The first page of a collection, at most {@code limit} nodes; its {@code next} cursor continues. */
    public <M, C extends CanList & CollPath<M, ?>> Page<M> list(C c, int limit) {
        return translated(() -> listing(c).limit(limit).send());
    }

    /** The page after {@code next} (a page's cursor). */
    public <M, C extends CanList & CollPath<M, ?>> Page<M> listAfter(C c, String next, int limit) {
        return translated(() -> listing(c).afterNext(next).limit(limit).send());
    }

    /** A listing builder initialized with this call's {@link AsOf} version, if any. */
    public <M, C extends CanList & CollPath<M, ?>> Db.ListReq<M> listing(C c) {
        refuseReadOfOwnWrite(c.path().text());
        Db.ListReq<M> list = db.list(c);
        Long v = AsOfInterceptor.version();
        return v == null ? list : list.asOf(v);
    }

    /** Insert or update the node's fields without replacing its children. */
    public <M, N, P extends NodePath<M>, C extends CanPut & CollPath<M, N>> void put(P p, C c, N n) {
        Txn t = txn();
        if (t != null) {
            translatedRun(() -> t.put(p, c, n));
            AggregateTransactionManager.noteWrite(db, p.path().text());
        } else {
            translated(() -> {
                Txn single = db.begin();
                single.put(p, c, n);
                return db.commit(single);
            });
        }
    }

    /** Delete a node and its subtree, doing nothing if the node is absent. */
    public <M, P extends CanDelete & NodePath<M>> void deleteIfExists(P p) {
        Txn t = txn();
        if (t != null) {
            translatedRun(() -> t.deleteIfExists(p));
            AggregateTransactionManager.noteWrite(db, p.path().text());
        } else {
            translated(() -> db.deleteIfExists(p));
        }
    }

    /** Insert {@code n} into collection {@code c}. */
    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n) {
        Txn t = txn();
        if (t != null) {
            translatedRun(() -> t.insert(c, n));
            AggregateTransactionManager.noteWrite(db, c.path().text());
        } else {
            translated(() -> db.insert(c, n));
        }
    }

    /** Change a node's fields: {@code update(Shelf.key("s1"), s -> s.setLabel("x"))}. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void update(P p, UnaryOperator<X> f) {
        Txn t = txn();
        if (t != null) {
            translatedRun(() -> t.update(p, f));
            AggregateTransactionManager.noteWrite(db, p.path().text());
        } else {
            translated(() -> db.update(p, f));
        }
    }

    /** Delete a node and its subtree. */
    public <M, P extends CanDelete & NodePath<M>> void delete(P p) {
        Txn t = txn();
        if (t != null) {
            translatedRun(() -> t.delete(p));
            AggregateTransactionManager.noteWrite(db, p.path().text());
        } else {
            translated(() -> db.delete(p));
        }
    }

    /**
     * In a transaction: the generated comparisons must hold when the transaction runs, else the
     * commit fails with a {@code ConcurrencyFailureException} and nothing is written
     * ({@code check(account, w -> w.balance(Order.GE, floor))}). A check outside a transaction has
     * nothing to be atomic with, and is refused (OliviaDB/oliviadb#251).
     */
    public <M, W extends Where, P extends CanCheck<W> & NodePath<M>> void check(P p, UnaryOperator<W> f) {
        Txn t = txn();
        if (t == null) {
            throw new IllegalStateException(
                    "check outside a transaction: use @Transactional(\"aggregateTransactionManager\")");
        }
        translatedRun(() -> t.check(p, f));
    }

    /**
     * Change a node by adding to a numeric field, and bind the field's new value: it is available
     * from {@link Bound#value()} once the outermost transaction has committed (inside a
     * {@code @Transactional} method, after the method returns). Outside a transaction the update is
     * sent at once as a transaction of its own and the value is available when this returns
     * (OliviaDB/oliviadb#251).
     */
    public <M, X extends Patch, T extends Number, P extends CanUpdate<X> & NodePath<M>> Bound<T> updateAs(
            P p, UnaryOperator<X> f, AddedField<M, T> field) {
        Txn t = txn();
        if (t != null) {
            return translated(() -> t.updateAs(p, f, field));
        }
        return translated(() -> {
            Txn own = db.begin();
            Bound<T> bound = own.updateAs(p, f, field);
            db.commit(own);
            return bound;
        });
    }

    /**
     * In a transaction: it applies only if the node is as it was at version {@code v} (else the
     * commit is a {@code ConcurrencyFailureException}). Outside one there is nothing to condition,
     * and it is refused.
     */
    public void unchangedSince(NodePath<?> p, long v) {
        Txn t = txn();
        if (t == null) {
            throw new IllegalStateException("unchangedSince outside a transaction");
        }
        translatedRun(() -> t.unchangedSince(p, v));
    }

    /**
     * As {@link #unchangedSince}, for the node and everything below it: a child changed, added or
     * removed since version {@code v} makes the commit a {@code ConcurrencyFailureException}
     * (OliviaDB/oliviadb#250).
     */
    public void unchangedSinceAggregate(NodePath<?> p, long v) {
        Txn t = txn();
        if (t == null) {
            throw new IllegalStateException("unchangedSinceAggregate outside a transaction");
        }
        translatedRun(() -> t.unchangedSinceAggregate(p, v));
    }
}
