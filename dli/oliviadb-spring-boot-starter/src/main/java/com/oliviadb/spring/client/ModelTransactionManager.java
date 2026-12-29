// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Tx;
import org.springframework.transaction.NestedTransactionNotSupportedException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@code @Transactional} for the model ({@code com.oliviadb.client.model}): the writes of the {@link EntityDb} bean on
 * the thread are queued and sent as one request at commit, and what the repositories read is what the commit depends on.
 * One attempt, no rerun: a node that changed under the method is a {@code ConcurrentUpdateException}. A rollback sends
 * nothing. {@code tx.check}, {@code increment} and the other calls of a transaction alone are on {@code
 * db.current()}. Propagation: REQUIRED and SUPPORTS join, REQUIRES_NEW suspends, NESTED is refused. It is not reactive.
 */
public class ModelTransactionManager extends AbstractPlatformTransactionManager {
    private final transient EntityDb db;

    /** Creates a Spring transaction manager joining entity-model transactions on {@code db}. */
    public ModelTransactionManager(EntityDb db) {
        this.db = db;
        setNestedTransactionAllowed(true);
        db.joining(() -> {
            Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
            return java.util.Optional.ofNullable(h == null ? null : h.tx);
        });
    }

    private static final class Holder {
        Tx tx;
        boolean rollbackOnly;
        /** A commit was tried: the transaction has ended, whatever came of it. */
        boolean committed;
    }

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
    protected Object doGetTransaction() {
        return new Transaction((Holder) TransactionSynchronizationManager.getResource(db));
    }

    @Override
    protected boolean isExistingTransaction(Object transaction) {
        return ((Transaction) transaction).holder != null;
    }

    @Override
    protected boolean useSavepointForNestedTransaction() {
        return false;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        if (definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_NESTED
                && isExistingTransaction(transaction)) {
            throw new NestedTransactionNotSupportedException(
                    "PROPAGATION_NESTED needs savepoints, and OliviaDB transactions have none");
        }
        AggregateTransactionManager.refuseReactive(definition);
        Holder h = new Holder();
        h.tx = db.begin();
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

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        // The model's exceptions, the application's declared ones among them, reach the caller as they are.
        Holder h = ((Transaction) status.getTransaction()).holder;
        h.committed = true;
        h.tx.commit();
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        Holder h = ((Transaction) status.getTransaction()).holder;
        // Spring rolls back after a commit that failed; there is nothing left to drop then.
        if (!h.committed) {
            h.tx.rollback();
        }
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
