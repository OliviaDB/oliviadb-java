// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanTree;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Txn;
import com.oliviadb.client.dsl.Versioned;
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

    /** A node; {@link OliviaDbException} with status 404 when there is none. */
    public <M, P extends CanGet & NodePath<M>> M get(P p) {
        return getVersioned(p).model();
    }

    /** A node with the version it was read at (for {@code unchangedSince}). */
    public <M, P extends CanGet & NodePath<M>> Versioned<M> getVersioned(P p) {
        Db.Get<M> g = db.get(p);
        Long v = AsOfInterceptor.version();
        return (v == null ? g : g.asOf(v)).sendVersioned();
    }

    /** A node, or empty when there is none (404). */
    public <M, P extends CanGet & NodePath<M>> Optional<M> find(P p) {
        try {
            return Optional.of(get(p));
        } catch (OliviaDbException e) {
            if (e.status() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** A node with its subtree (the aggregate when {@code p} is a root). */
    public <M, P extends CanTree & NodePath<M>> M tree(P p) {
        Db.TreeGet<M> g = db.get(p).tree();
        Long v = AsOfInterceptor.version();
        return (v == null ? g : g.asOf(v)).send();
    }

    /** The first page of a collection, at most {@code limit} nodes; its {@code next} cursor continues. */
    public <M, C extends CanList & CollPath<M, ?>> Page<M> list(C c, int limit) {
        Db.ListReq<M> l = db.list(c).limit(limit);
        Long v = AsOfInterceptor.version();
        return (v == null ? l : l.asOf(v)).send();
    }

    /** The page after {@code next} (a page's cursor). */
    public <M, C extends CanList & CollPath<M, ?>> Page<M> listAfter(C c, String next, int limit) {
        Db.ListReq<M> l = db.list(c).afterNext(next).limit(limit);
        Long v = AsOfInterceptor.version();
        return (v == null ? l : l.asOf(v)).send();
    }

    /** Insert {@code n} into collection {@code c}. */
    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n) {
        Txn t = txn();
        if (t != null) {
            t.insert(c, n);
        } else {
            db.insert(c, n).send();
        }
    }

    /** Change a node's fields: {@code update(Shelf.key("s1"), s -> s.setLabel("x"))}. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void update(P p, UnaryOperator<X> f) {
        Txn t = txn();
        if (t != null) {
            t.update(p, f);
        } else {
            db.update(p, f);
        }
    }

    /** Delete a node and its subtree. */
    public <M, P extends CanDelete & NodePath<M>> void delete(P p) {
        Txn t = txn();
        if (t != null) {
            t.delete(p);
        } else {
            db.delete(p).send();
        }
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
        t.unchangedSince(p, v);
    }
}
