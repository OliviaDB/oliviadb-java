// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Txn;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@code @Transactional} for the typed client: a transaction collects the writes that {@link
 * AggregateTemplate} makes on the thread ({@link Db#begin}) and sends them as one request at
 * commit ({@link Db#commit}, {@code POST /v1/txn}): all of them or none (spec {@code sdk-dsl.md},
 * transactions). A rollback sends nothing. Reads inside go to the server at once and see what is
 * committed, not the transaction's own writes. A failed precondition at commit ({@code
 * unchangedSince}, 412) is a {@link ConcurrencyFailureException}: nothing was written, and the
 * caller may run the work again. Propagation: REQUIRED and SUPPORTS join, REQUIRES_NEW suspends,
 * NESTED is refused (the server has no savepoints).
 */
public class AggregateTransactionManager extends AbstractPlatformTransactionManager {
    private final transient Db db;

    public AggregateTransactionManager(Db db) {
        this.db = db;
        setNestedTransactionAllowed(false);
    }

    /** The transaction bound to the thread for {@code db}, or null. */
    public static Txn current(Db db) {
        Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
        return h == null ? null : h.txn;
    }

    /** Whether the thread's transaction for {@code db} is read-only. */
    static boolean readOnly(Db db) {
        Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
        return h != null && h.readOnly;
    }

    static final class Holder {
        Txn txn;
        boolean readOnly;
    }

    @Override
    protected Object doGetTransaction() {
        Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
        return h != null ? h : new Holder();
    }

    @Override
    protected boolean isExistingTransaction(Object transaction) {
        return ((Holder) transaction).txn != null;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        Holder h = (Holder) transaction;
        h.txn = db.begin();
        h.readOnly = definition.isReadOnly();
        TransactionSynchronizationManager.bindResource(db, h);
    }

    @Override
    protected Object doSuspend(Object transaction) {
        return TransactionSynchronizationManager.unbindResource(db);
    }

    @Override
    protected void doResume(Object transaction, Object suspended) {
        TransactionSynchronizationManager.bindResource(db, suspended);
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        Holder h = (Holder) status.getTransaction();
        try {
            db.commit(h.txn);
        } catch (OliviaDbException e) {
            if (e.status() == 412) {
                throw new ConcurrencyFailureException(
                        "a precondition of the transaction failed: nothing was written", e);
            }
            throw new DataAccessResourceFailureException("the transaction was not committed: " + e.getMessage(), e);
        }
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        // Nothing was sent: dropping the collected operations is the rollback.
    }

    @Override
    protected void doSetRollbackOnly(DefaultTransactionStatus status) {
        // The outer transaction's commit sees it through the status; nothing to mark here.
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
        Holder h = (Holder) transaction;
        if (TransactionSynchronizationManager.hasResource(db)) {
            TransactionSynchronizationManager.unbindResource(db);
        }
        h.txn = null;
        h.readOnly = false;
    }
}
