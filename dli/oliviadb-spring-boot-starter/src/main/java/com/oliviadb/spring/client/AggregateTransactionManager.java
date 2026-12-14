// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Txn;
import com.oliviadb.client.dsl.Written;
import java.util.Optional;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.NestedTransactionNotSupportedException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code @Transactional} for the typed client: a transaction collects the writes that {@link
 * AggregateTemplate} makes on the thread ({@link Db#begin}) and sends them as one request at
 * commit ({@link Db#commit}, {@code POST /v1/txn}): all of them or none (spec {@code sdk-dsl.md},
 * transactions). A rollback sends nothing. Reads inside go to the server at once and see what is
 * committed, not the transaction's own writes. A failed precondition at commit ({@code
 * unchangedSince}, 412) is a {@link OptimisticLockingFailureException}: nothing was written, and the
 * caller may run the work again. Propagation: REQUIRED and SUPPORTS join, REQUIRES_NEW suspends,
 * NESTED is refused (the server has no savepoints).
 */
public class AggregateTransactionManager extends AbstractPlatformTransactionManager {
    private final transient Db db;
    private final transient ThreadLocal<Written> lastCommitted = new ThreadLocal<>();

    public AggregateTransactionManager(Db db) {
        this.db = db;
        // Allowed only so that Spring reaches doBegin, which refuses it with a message that fits:
        // Spring's own refusal names this property, which cannot help (no savepoints).
        setNestedTransactionAllowed(true);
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

    private static final class Holder {
        Txn txn;
        boolean readOnly;
        boolean rollbackOnly;
    }

    /** Spring may reuse this handle for REQUIRES_NEW, but not the suspended resource. */
    private static final class Transaction implements SmartTransactionObject {
        Holder holder;

        Transaction(Holder holder) {
            this.holder = holder;
        }

        @Override
        public boolean isRollbackOnly() {
            return holder != null && holder.rollbackOnly;
        }
    }

    @Override
    protected boolean useSavepointForNestedTransaction() {
        return false;
    }

    @Override
    protected Object doGetTransaction() {
        return new Transaction((Holder) TransactionSynchronizationManager.getResource(db));
    }

    @Override
    protected boolean isExistingTransaction(Object transaction) {
        return ((Transaction) transaction).holder != null;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        if (definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_NESTED
                && isExistingTransaction(transaction)) {
            throw new NestedTransactionNotSupportedException(
                    "PROPAGATION_NESTED needs savepoints, and OliviaDB transactions have none (the writes are sent as"
                            + " one request at commit: all of them or none). Use REQUIRED to join the outer"
                            + " transaction, or REQUIRES_NEW for an independent one.");
        }
        Holder h = new Holder();
        h.txn = db.begin();
        h.readOnly = definition.isReadOnly();
        TransactionSynchronizationManager.bindResource(db, h);
        ((Transaction) transaction).holder = h;
    }

    @Override
    protected Object doSuspend(Object transaction) {
        Object suspended = TransactionSynchronizationManager.unbindResource(db);
        ((Transaction) transaction).holder = null;
        return suspended;
    }

    @Override
    protected void doResume(Object transaction, Object suspended) {
        TransactionSynchronizationManager.bindResource(db, suspended);
    }

    /**
     * Run {@code work} in a transaction (joining an active one, or starting and committing a new
     * one) and return the server's commit {@link Written} when this call committed the transaction,
     * or {@link Optional#empty()} when it joined an outer transaction that has not committed yet.
     */
    public Optional<Written> executeAndReturnCommit(Runnable work) {
        boolean joining = current(db) != null;
        if (!joining) {
            lastCommitted.remove();
        }
        try {
            new TransactionTemplate(this).executeWithoutResult(status -> work.run());
            return joining ? Optional.empty() : Optional.ofNullable(lastCommitted.get());
        } finally {
            if (!joining) {
                lastCommitted.remove();
            }
        }
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        Holder h = ((Transaction) status.getTransaction()).holder;
        try {
            lastCommitted.set(db.commit(h.txn));
        } catch (OliviaDbException e) {
            if (e.status() == 412) {
                throw new OptimisticLockingFailureException(
                        "a precondition of the transaction failed: nothing was written", e);
            }
            if (e.status() == 409) {
                // An insert of a key that exists (or a unique index entry that is taken): Spring's
                // exception for a duplicate key, as persisting a new entity of an existing id gives.
                throw new org.springframework.dao.DuplicateKeyException(
                        "the transaction was not committed: " + e.getMessage(), e);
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
        ((Transaction) status.getTransaction()).holder.rollbackOnly = true;
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
        TransactionSynchronizationManager.unbindResource(db);
        ((Transaction) transaction).holder = null;
    }
}
