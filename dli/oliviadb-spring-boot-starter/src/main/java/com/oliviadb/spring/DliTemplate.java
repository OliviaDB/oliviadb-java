// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import com.oliviadb.dli.DliException;
import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import java.util.function.Function;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs DL/I work with a scheduled PSB. Inside a transaction of {@link OliviaDbTransactionManager}
 * the program is the transaction's (scheduled at first use, committed or backed out with
 * the transaction); outside one, each call of {@link #execute} is its own unit of work
 * (normal end commits, an exception ends the program abnormally and discards its
 * updates). DL/I exceptions become Spring's {@link DataAccessException}s.
 */
public class DliTemplate {
    private final OliviaDbSystem sys;
    private final Runtime rt;
    private final OliviaDbProperties props;
    private final DliExceptionTranslator translator = new DliExceptionTranslator();

    /** Creates a DL/I template backed by {@code sys}, {@code rt}, and lock-wait settings in {@code props}. */
    public DliTemplate(OliviaDbSystem sys, Runtime rt, OliviaDbProperties props) {
        this.sys = sys;
        this.rt = rt;
        this.props = props;
    }

    /** Returns the runtime character encoding and byte order used when scheduling PSBs. */
    public Runtime runtime() {
        return rt;
    }

    /** Returns the underlying {@link OliviaDbSystem}. */
    public OliviaDbSystem system() {
        return sys;
    }

    DliProgram schedule(String psb) {
        return sys.schedule(psb, rt).lockWait(props.getLockWaitRetries(), props.getLockWaitMillis());
    }

    /**
     * The program of the current transaction for a PSB (scheduled at its first use and ended
     * with the transaction), or null when no transaction of {@link OliviaDbTransactionManager} is
     * active.
     */
    public DliProgram transactionProgram(String psb) {
        OliviaDbTransactionManager.Holder h =
                (OliviaDbTransactionManager.Holder) TransactionSynchronizationManager.getResource(sys);
        return h == null ? null : h.program(psb, this);
    }

    /** A program of its own for a PSB: the caller ends it ({@code close} commits, {@code abort} discards). */
    public DliProgram open(String psb) {
        return schedule(psb);
    }

    /** A read-only program of its own seeing the databases at an OliviaDB version ({@code oliviadb_schedule_at}). */
    public DliProgram openAt(String psb, long version) {
        return sys.scheduleAt(psb, rt, version).lockWait(props.getLockWaitRetries(), props.getLockWaitMillis());
    }

    /** A DL/I exception as Spring's {@link DataAccessException}; other exceptions as they are. */
    public RuntimeException translate(RuntimeException e) {
        DataAccessException d = translator.translateExceptionIfPossible(e);
        return d != null ? d : e;
    }

    /** Runs {@code work} against {@code psb}, joining any active Spring transaction or committing/aborting its own unit of work, and translating {@link DliException} to Spring {@link DataAccessException}. */
    public <T> T execute(String psb, Function<DliProgram, T> work) {
        OliviaDbTransactionManager.Holder h =
                (OliviaDbTransactionManager.Holder) TransactionSynchronizationManager.getResource(sys);
        try {
            if (h != null) {
                return work.apply(h.program(psb, this));
            }
            DliProgram p = schedule(psb);
            T r;
            try {
                r = work.apply(p);
            } catch (RuntimeException | Error e) {
                p.abort();
                throw e;
            }
            p.close();
            return r;
        } catch (DliException e) {
            DataAccessException d = translator.translateExceptionIfPossible(e);
            throw d != null ? d : e;
        }
    }
}
