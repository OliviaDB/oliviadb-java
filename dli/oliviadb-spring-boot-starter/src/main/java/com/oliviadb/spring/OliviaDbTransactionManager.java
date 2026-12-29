// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transactions as DL/I units of work: the programs (PSBs) a transaction uses are
 * scheduled at first use and bound to it; commit ends them normally (their updates are
 * committed, locks released), rollback ends them abnormally (updates discarded). One
 * transaction per thread; nested transactions are not supported (REQUIRES_NEW suspends).
 *
 * <p><b>Threads.</b> One manager (a singleton bean) serves every thread. Spring binds a
 * transaction to the thread that began it ({@code TransactionSynchronizationManager}), so its
 * programs are used by that thread only: do not hand repositories' results that load lazily, or
 * the transaction's work, to another thread (an {@code @Async} method or a parallel stream runs
 * outside the caller's transaction). Concurrent transactions on different threads run at the same
 * time on the shared {@link OliviaDbSystem}.
 */
public class OliviaDbTransactionManager extends AbstractPlatformTransactionManager {
    private final OliviaDbSystem sys;

    /** The programs of one transaction. */
    static final class Holder {
        final Map<String, DliProgram> programs = new LinkedHashMap<>();
        boolean rollbackOnly;

        DliProgram program(String psb, DliTemplate t) {
            return programs.computeIfAbsent(psb, t::schedule);
        }
    }

    /** Creates a Spring transaction manager binding scheduled DL/I programs on {@code sys} to transactions. */
    public OliviaDbTransactionManager(OliviaDbSystem sys) {
        this.sys = sys;
    }

    @Override
    protected Object doGetTransaction() {
        return new Object[] {TransactionSynchronizationManager.getResource(sys)};
    }

    @Override
    protected boolean isExistingTransaction(Object tx) {
        return ((Object[]) tx)[0] != null;
    }

    @Override
    protected void doBegin(Object tx, TransactionDefinition def) {
        if (def.getIsolationLevel() != TransactionDefinition.ISOLATION_DEFAULT) {
            throw new org.springframework.transaction.InvalidIsolationLevelException(
                    "DL/I has one isolation: its locks");
        }
        Holder h = new Holder();
        ((Object[]) tx)[0] = h;
        TransactionSynchronizationManager.bindResource(sys, h);
    }

    @Override
    protected Object doSuspend(Object tx) {
        ((Object[]) tx)[0] = null;
        return TransactionSynchronizationManager.unbindResource(sys);
    }

    @Override
    protected void doResume(Object tx, Object suspended) {
        TransactionSynchronizationManager.bindResource(sys, suspended);
    }

    private static Holder holder(DefaultTransactionStatus s) {
        return (Holder) ((Object[]) s.getTransaction())[0];
    }

    @Override
    protected void doCommit(DefaultTransactionStatus s) {
        List<RuntimeException> errors = new ArrayList<>();
        for (DliProgram p : holder(s).programs.values()) {
            try {
                p.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
        }
        if (!errors.isEmpty()) {
            throw new TransactionSystemException(
                    "commit failed: " + errors.get(0).getMessage(), errors.get(0));
        }
    }

    @Override
    protected void doRollback(DefaultTransactionStatus s) {
        for (DliProgram p : holder(s).programs.values()) {
            p.abort();
        }
    }

    @Override
    protected void doSetRollbackOnly(DefaultTransactionStatus s) {
        holder(s).rollbackOnly = true;
    }

    @Override
    protected void doCleanupAfterCompletion(Object tx) {
        Holder h = (Holder) ((Object[]) tx)[0];
        if (h != null) {
            TransactionSynchronizationManager.unbindResourceIfPossible(sys);
            for (DliProgram p : h.programs.values()) {
                p.abort();
            }
            h.programs.clear();
        }
    }
}
