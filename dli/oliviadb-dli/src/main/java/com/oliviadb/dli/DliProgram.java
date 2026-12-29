// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import com.oliviadb.dli.jni.Jni;
import java.util.ArrayList;
import java.util.List;

/**
 * A scheduled program (a PSB) and its PCBs. Used by one thread at a time, as a region.
 * {@link #close()} ends it normally (commit); {@link #abort()} discards its work.
 *
 * <p><b>Threads.</b> Not thread-safe: schedule one program per thread or per unit of work (the
 * Spring transaction manager does this per transaction) and never call one from two threads at
 * once. Programs of one {@link OliviaDbSystem} on different threads run at the same time; a call
 * that needs a lock another program holds is retried ({@link #lockWait}).
 */
public final class DliProgram implements AutoCloseable {
    final OliviaDbSystem sys;
    final Jni.Prog handle;
    final Runtime rt;
    private final List<Pcb> pcbs = new ArrayList<>();
    private boolean ended;
    /** How often a call that waits for another program's lock is retried, and the pause. */
    int waitRetries = 1000;

    long waitMillis = 5;

    /** Retries and pause for calls that wait for another program's lock. */
    public DliProgram lockWait(int retries, long millis) {
        this.waitRetries = retries;
        this.waitMillis = millis;
        return this;
    }

    final String psb;

    /** The library's number of this program, not reused within the process. */
    private final long id;

    private Object owner;

    /** What the host knows this program by: {@link #waitingFor} of another program answers with it. */
    public DliProgram owner(Object token) {
        this.owner = token;
        return this;
    }

    /** What {@link #owner(Object)} was given, or null. */
    public Object owner() {
        return owner;
    }

    /**
     * Who blocks this program's call that threw {@link DliException.LockWaitException}, as of now: the
     * programs that hold a lock it needs and the programs queued before it, each as its {@link
     * #owner()} (else the program). Empty when nothing blocks it any more (make the call again) or
     * its last call did not wait. A program is used by one thread: ask after the exception, not while
     * a call of this program runs.
     *
     * @throws IllegalStateException in client mode, where a call that needs a lock waits in the server
     */
    public List<Object> waitingFor() {
        long[] ids = new long[8];
        int n = Jni.waitingFor(handle, ids);
        while (n > ids.length) {
            ids = new long[n];
            n = Jni.waitingFor(handle, ids);
        }
        if (n < 0) {
            throw LibraryException.of("waitingFor: " + Jni.lastError());
        }
        List<Object> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            // A program that ended since the library answered holds nothing any more.
            DliProgram holder = sys.programs.get(ids[i]);
            if (holder != null) {
                out.add(holder.owner != null ? holder.owner : holder);
            }
        }
        return out;
    }

    /**
     * Client mode: whether this program's last commit point committed, false also when it asked for
     * none. Ask after a {@link DliException.LostException} of this program; it answers for this
     * program alone, also after the program has ended.
     *
     * @throws DliException.LostException while the server cannot be reached
     * @throws IllegalStateException for a system that is not bound to a DL/I server
     */
    public boolean outcome() {
        int rc = Jni.programOutcome(sys.handle, id);
        if (rc == -5) {
            throw new DliException.LostException("outcome: " + Jni.lastError());
        }
        if (rc < 0) {
            throw new IllegalStateException("outcome: " + Jni.lastError());
        }
        return rc == 1;
    }

    private DliException.LockWaitException lockWait(String message) {
        try {
            return new DliException.LockWaitException(message, waitingFor(), null);
        } catch (IllegalStateException e) {
            return new DliException.LockWaitException(message, null, e.getMessage());
        }
    }

    DliProgram(OliviaDbSystem sys, Jni.Prog handle, Runtime rt, String psb) {
        this.psb = psb;
        this.sys = sys;
        this.handle = handle;
        this.rt = rt;
        this.id = Jni.programId(handle);
        sys.programs.put(id, this);
        int n = Jni.pcbCount(handle);
        for (int i = 0; i < n; i++) {
            byte[] mask = new byte[Jni.maskLen(handle, i)];
            Jni.maskInit(handle, i, mask);
            pcbs.add(new Pcb(this, i, mask));
        }
    }

    /** Returns the character encoding and byte order configured for this scheduled program. */
    public Runtime runtime() {
        return rt;
    }

    /** The I/O PCB. */
    public Pcb ioPcb() {
        return pcbs.get(0);
    }

    /** Database PCB n (1-based, in PSB order). */
    public Pcb pcb(int n) {
        return pcbs.get(n);
    }

    /** Returns the number of database PCBs defined in this program's PSB (excluding the I/O PCB). */
    public int pcbCount() {
        return pcbs.size() - 1;
    }

    /** Returns the scheduled PSB name. */
    public String psb() {
        return psb;
    }

    int call(int pcb, byte[] func, byte[] mask, byte[][] args) {
        CallObserver obs = sys.observer;
        if (obs == null) {
            return callWaiting(pcb, func, mask, args, null);
        }
        long t0 = System.nanoTime();
        int[] waits = {0};
        String st = "  ";
        try {
            int rc = callWaiting(pcb, func, mask, args, waits);
            st = rc == 0 ? "  " : "" + (char) ((rc >> 8) & 0xFF) + (char) (rc & 0xFF);
            return rc;
        } catch (DliException.DliAbendException e) {
            st = "AB";
            throw e;
        } catch (DliException.LockWaitException e) {
            st = "WT";
            throw e;
        } finally {
            String db = pcb == 0 ? "IOPCB" : pcbs.get(pcb).dbdName();
            obs.call(psb, db, new String(func, rt.charset).trim(), st, System.nanoTime() - t0, waits[0]);
        }
    }

    private int callWaiting(int pcb, byte[] func, byte[] mask, byte[][] args, int[] waits) {
        for (int k = 0; ; k++) {
            int rc = Jni.call(handle, pcb, func, mask, args);
            if (rc == -3 && k < waitRetries) {
                if (waits != null) {
                    waits[0]++;
                }
                try {
                    Thread.sleep(waitMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                continue;
            }
            if (rc == -2) {
                throw new DliException.DliAbendException(Jni.abendCode(handle));
            }
            if (rc == -5) {
                throw new DliException.LostException("call: " + Jni.lastError());
            }
            if (rc == -1) {
                throw LibraryException.of("call: " + Jni.lastError());
            }
            if (rc == -3) {
                throw lockWait("call: still waiting for a lock after " + waitRetries + " retries");
            }
            return rc;
        }
    }

    /** A sync point: commit, release locks, positions reset (as after SYNC). */
    public void sync() {
        OliviaDbSystem.check(Jni.sync(handle), "sync");
    }

    /** Back out the unit of work, release locks, reset positions; the program stays scheduled. */
    public void backout() {
        OliviaDbSystem.check(Jni.backout(handle), "backout");
    }

    /**
     * Whether the program has ended: closed, aborted, or ended abnormally by a call. After an
     * abnormal end its unit of work is backed out; {@link #close()} or {@link #abort()} still
     * releases it.
     */
    public boolean isEnded() {
        if (ended) {
            return true;
        }
        String abend = Jni.abendCode(handle);
        return abend != null && !abend.isEmpty();
    }

    /** The system the program was scheduled from. */
    public OliviaDbSystem system() {
        return sys;
    }

    /** The program's name for its layout bindings (default: the PSB name). */
    public DliProgram programName(String name) {
        OliviaDbSystem.check(Jni.setProgramName(handle, name), "program name");
        return this;
    }

    /**
     * The layout (a local number of the registry, 0: none) and variant (1-based index into
     * the layout's variants, -1: none) that the next call's writes of {@code segment} record
     * with the stored version.
     */
    public void writeLayout(String segment, int layout, int variant) {
        OliviaDbSystem.check(Jni.setWriteLayout(handle, segment, layout, variant), "write layout");
    }

    /**
     * A call site's layout (C ABI 16, {@code oliviadb_call_layout}; spec {@code dli-programs.md}
     * 3.5): the layout of the I/O area of this program's next call through database PCB {@code
     * pcb} (1-based), as JSON of spec {@code schema.md} 4.1 with its {@code source} ({@code kind},
     * {@code name}, and the source's {@code text}); {@code variant} the REDEFINES variant the
     * writes record (1-based, -1: none). The layout is registered in the PCB's database (the same
     * layout keeps its number) and the next call's writes of its segment record it. The same in
     * process and through a DL/I server (client mode). Returns the layout's local number.
     *
     * @throws DliException.LostException when the connection to the server ended
     * @throws IllegalStateException when the layout is refused (no such PCB or segment, a layout
     *     that does not fit the segment, a node that refuses registration)
     */
    public int callLayout(int pcb, String json, int variant) {
        long n = Jni.callLayout(handle, pcb, json, variant);
        if (n == -5) {
            throw new DliException.LostException("call layout: " + Jni.lastError());
        }
        if (n < 0) {
            throw LibraryException.of("call layout: " + Jni.lastError());
        }
        return (int) n;
    }

    /** End abnormally: discard the unit of work. */
    public void abort() {
        if (!ended) {
            ended = true;
            sys.programs.remove(id);
            Jni.abort(handle);
        }
    }

    /** End normally: commit. */
    @Override
    public void close() {
        if (!ended) {
            ended = true;
            sys.programs.remove(id);
            OliviaDbSystem.check(Jni.terminate(handle), "terminate");
        }
    }
}
