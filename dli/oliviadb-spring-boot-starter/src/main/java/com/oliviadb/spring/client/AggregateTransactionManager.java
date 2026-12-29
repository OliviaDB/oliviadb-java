// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Txn;
import com.oliviadb.client.dsl.Written;
import java.lang.reflect.Method;
import java.util.Optional;
import org.springframework.core.ReactiveAdapterRegistry;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.NestedTransactionNotSupportedException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * {@code @Transactional} for the typed client: a transaction collects the writes that {@link
 * AggregateTemplate} makes on the thread ({@link Db#begin}) and sends them as one request at
 * commit ({@link Db#commit}, {@code POST /v1/txn}): all of them or none (spec {@code sdk-dsl.md},
 * transactions). A rollback sends nothing. Reads inside are outside the transaction: they go to the
 * server at once, see what is committed, not the transaction's own writes, and two of them may see
 * different versions. A failed precondition at commit ({@code
 * unchangedSince}, 412) is a {@link OptimisticLockingFailureException}: nothing was written, and the
 * caller may run the work again; a failed {@code check} is the {@link ConditionFailedException}
 * subtype, and the other refusals are as {@link AggregateExceptionTranslator} lists. Propagation: REQUIRED and SUPPORTS join, REQUIRES_NEW suspends,
 * NESTED is refused (the server has no savepoints).
 *
 * <p>The manager is not reactive: a transaction is bound to the calling thread, and the writes of
 * a method that returns a {@code Mono}, {@code Flux} or other reactive type run later, at
 * subscription, on other threads. {@code @Transactional} on such a method is therefore refused
 * with an {@link IllegalTransactionStateException} when the transaction would begin (at the call),
 * instead of committing an empty transaction around the assembly of the pipeline and leaving the
 * writes outside any transaction (OliviaDB/oliviadb#307). Use {@link #executeAndReturnCommit} or a
 * {@link TransactionTemplate} inside the pipeline's blocking part, or a blocking method.
 */
public class AggregateTransactionManager extends AbstractPlatformTransactionManager {
    private final transient Db db;
    private final transient ThreadLocal<Written> lastCommitted = new ThreadLocal<>();

    /** Creates a Spring transaction manager collecting typed aggregate writes on {@code db} per transaction. */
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

    /** Remember that the thread's transaction for {@code db} writes {@code path} (see {@link #overlapsWrite}). */
    static void noteWrite(Db db, String path) {
        Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
        if (h != null) {
            h.written.add(path);
        }
    }

    /**
     * The path the thread's transaction has written that a read of {@code path} would have to see
     * (the same node or collection, one below it, or one above it), or null. The transaction sends its
     * operations at its commit, so such a read would answer what is stored, not what the transaction
     * has written (OliviaDB/oliviadb#249).
     */
    static String overlapsWrite(Db db, String path) {
        Holder h = (Holder) TransactionSynchronizationManager.getResource(db);
        if (h == null) {
            return null;
        }
        for (String w : h.written) {
            if (w.equals(path) || w.startsWith(path + "/") || path.startsWith(w + "/")) {
                return w;
            }
        }
        return null;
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
        /** Paths this transaction has written (texts of nodes, or of the collections it inserted into). */
        final java.util.List<String> written = new java.util.ArrayList<>();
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
        refuseReactive(definition);
        Holder h = new Holder();
        h.txn = db.begin();
        h.readOnly = definition.isReadOnly();
        TransactionSynchronizationManager.bindResource(db, h);
        ((Transaction) transaction).holder = h;
    }

    /**
     * The definition of a {@code @Transactional} method is named {@code package.Class.method}: refuse
     * when a method of that name returns a reactive type (an overload set that mixes reactive and
     * blocking methods is refused too, as the method itself is not known here).
     */
    static void refuseReactive(TransactionDefinition definition) {
        String name = definition.getName();
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot <= 0) {
            return;
        }
        Class<?> type;
        try {
            type = ClassUtils.forName(name.substring(0, dot), ClassUtils.getDefaultClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return;
        }
        String method = name.substring(dot + 1);
        for (Method m : ReflectionUtils.getAllDeclaredMethods(type)) {
            if (m.getName().equals(method) && isReactive(m.getReturnType())) {
                throw new IllegalTransactionStateException("@Transactional on " + name + ", which returns "
                        + m.getReturnType().getName()
                        + ": AggregateTransactionManager is not reactive (its transaction is bound to the thread, and"
                        + " the writes of a reactive pipeline run later, at subscription, outside it). Return a"
                        + " plain value and run the writes in the method, or open the transaction inside the"
                        + " pipeline with AggregateTransactionManager.executeAndReturnCommit.");
            }
        }
    }

    private static boolean isReactive(Class<?> returnType) {
        return java.util.concurrent.Flow.Publisher.class.isAssignableFrom(returnType)
                || ReactiveAdapterRegistry.getSharedInstance().getAdapter(returnType) != null;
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
            // 412 (a changed node, or a check that did not hold), 409 (an insert of a key that exists,
            // or a unique index entry that is taken), and the rest as AggregateExceptionTranslator says.
            throw AggregateExceptionTranslator.translate(e, "the transaction was not committed");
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
