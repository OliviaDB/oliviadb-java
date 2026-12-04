// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import com.oliviadb.dli.jni.Native;
import java.nio.file.Path;

/**
 * The databases of one OliviaDB store directory, with their DBD/PSB definitions.
 *
 * <p><b>Threads.</b> Thread-safe: open one system per store (or one per DL/I server) and share
 * it; it serves programs scheduled on several threads at once, each call holding the system's
 * lock for its duration ({@code oliviadb_dli.h}, "Online use"). Each {@link DliProgram} is used by
 * one thread at a time. Close the system when the application stops, after its programs have
 * ended.
 */
public final class OliviaDbSystem implements AutoCloseable {
    final long handle;
    volatile CallObserver observer;
    private boolean closed;

    private OliviaDbSystem(long h) {
        this.handle = h;
    }

    /** Open (or create) the store; {@code sync}: every commit is durable when it returns. */
    public static OliviaDbSystem open(Path dir, boolean sync) {
        long h = Native.open(dir.toString(), sync ? 1 : 0);
        if (h == 0) {
            throw new IllegalStateException("oliviadb_open: " + Native.lastError());
        }
        return new OliviaDbSystem(h);
    }

    public static OliviaDbSystem open(Path dir) {
        return open(dir, true);
    }

    /**
     * A system bound to the DL/I server at {@code address} ({@code host:port}, the native protocol over
     * TLS; or {@code unix:/path}): its programs' calls run in the server (client mode, C ABI 14).
     * {@link OliviaDbSystem#open} does the same when {@code OLIVIADB_DLI_SERVER} is set.
     */
    public static OliviaDbSystem connect(String address, ConnectOptions options) {
        long h = Native.connect(address, options.json());
        if (h == 0) {
            throw new IllegalStateException("oliviadb_connect: " + Native.lastError());
        }
        return new OliviaDbSystem(h);
    }

    /** Whether this system is bound to a DL/I server (client mode). */
    public boolean isRemote() {
        return Native.isRemote(handle) == 1;
    }

    /**
     * Client mode, after a {@link DliException.LostException}: connect again (the same session) and
     * say whether the last commit point asked for committed.
     */
    public boolean outcome() {
        int rc = Native.outcome(handle);
        if (rc == -5) {
            throw new DliException.LostException("outcome: " + Native.lastError());
        }
        if (rc < 0) {
            throw new IllegalStateException("outcome: " + Native.lastError());
        }
        return rc == 1;
    }

    static void check(int rc, String what) {
        if (rc == -5) {
            throw new DliException.LostException(what + ": " + Native.lastError());
        }
        if (rc != 0) {
            throw new IllegalStateException(what + ": " + Native.lastError());
        }
    }

    /** Import DBDGEN or PSBGEN source text. */
    public OliviaDbSystem define(String source) {
        check(Native.define(handle, source), "define");
        return this;
    }

    /** Import every *.dbd and *.psb file of a directory. */
    public OliviaDbSystem loadLibrary(Path dir) {
        check(Native.loadLibrary(handle, dir.toString()), "load library " + dir);
        return this;
    }

    public OliviaDbSystem mapDatabase(String dbd, Path path) {
        check(Native.mapDatabase(handle, dbd, path.toString()), "map " + dbd);
        return this;
    }

    /** HALDB partitions as DBRC command text (INIT.DB ... TYPHALDB, INIT.PART ...). */
    public OliviaDbSystem definePartitions(String dbrcText, Runtime rt) {
        if (Native.definePartitions(handle, dbrcText, rt.code) < 0) {
            throw new IllegalStateException("partitions: " + Native.lastError());
        }
        return this;
    }

    /** HALDB control statements (DD DFSHALDB) for programs scheduled from now on; "" clears. */
    public OliviaDbSystem haldbControl(String text) {
        check(Native.setHaldbControl(handle, text), "HALDB control statements");
        return this;
    }

    /** Observe every DL/I call of programs scheduled from this system (null: none). */
    public OliviaDbSystem observe(CallObserver o) {
        this.observer = o;
        return this;
    }

    /** Online region semantics (ROLB backs out and goes on). */
    public OliviaDbSystem online(boolean on) {
        check(Native.setOnline(handle, on ? 1 : 0), "online");
        return this;
    }

    /** Schedule a program with a PSB. */
    public DliProgram schedule(String psb, Runtime rt) {
        long p = Native.schedule(handle, psb, rt.code);
        if (p == 0) {
            throw new IllegalStateException("schedule " + psb + ": " + Native.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /**
     * Schedule the program of a DL/I batch step with its BKO= setting and whether its log is
     * on disk (native ABI version 7). Dynamic backout needs both (IMS System Definition, "BKO=
     * parameter for procedures": the default is N, Y applies only with the log on DASD): a
     * ROLB without an I/O area, SETS and ROLS then back out, otherwise they get AL.
     * {@link #schedule} schedules as BKO=N.
     */
    public DliProgram scheduleBatch(String psb, Runtime rt, boolean bko, boolean diskLog) {
        long p = Native.scheduleBatch(handle, psb, rt.code, bko, diskLog);
        if (p == 0) {
            throw new IllegalStateException("schedule " + psb + ": " + Native.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /** A read-only program seeing the databases as of an OliviaDB version. */
    public DliProgram scheduleAt(String psb, Runtime rt, long version) {
        long p = Native.scheduleAt(handle, psb, rt.code, version);
        if (p == 0) {
            throw new IllegalStateException("schedule " + psb + " at " + version + ": " + Native.lastError());
        }
        return new DliProgram(this, p, rt, psb);
    }

    /**
     * The OliviaDB version that holds database {@code dbd} as it was at source time {@code time}
     * (store clock of an applied change capture log), or empty when no unit was applied that
     * early (the JNI binding returns 0 for none: commit versions start above 0). Only databases fed by change capture have source times.
     */
    public java.util.OptionalLong versionAt(String dbd, long time) {
        long v = Native.versionAt(handle, dbd, time);
        if (v == -1) {
            throw new IllegalStateException("version at " + time + ": " + Native.lastError());
        }
        return v == 0 ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(v);
    }

    /**
     * Register a layout (its JSON form, {@code spec/schema.md} 4.1, with or without
     * {@code source}) for a node type of database {@code dbd}: its local number in the
     * store's layout registry, the same for the same layout.
     */
    public int registerLayout(String dbd, String json) {
        long n = Native.registerLayout(handle, dbd, json);
        if (n < 0) {
            throw new IllegalStateException("register layout: " + Native.lastError());
        }
        return (int) n;
    }

    /** Make a registered layout the default of a segment type. */
    public OliviaDbSystem defaultLayout(String dbd, String segment, int number) {
        check(Native.setSegmentLayout(handle, null, dbd, segment, number), "default layout");
        return this;
    }

    /** Bind a registered layout to the writes of a program (its name, or its PSB name). */
    public OliviaDbSystem bindLayout(String program, String dbd, String segment, int number) {
        check(Native.setSegmentLayout(handle, program, dbd, segment, number), "bind layout");
        return this;
    }

    /**
     * Write a database as of an OliviaDB version (-1: the latest) to a file as JSON lines, one per
     * database record, each segment decoded by the layout its writer recorded; the segment count.
     */
    public long exportJson(String dbd, long version, java.nio.file.Path file) {
        long n = Native.exportJson(handle, dbd, version, file.toString());
        if (n < 0) {
            throw new IllegalStateException("JSON export of " + dbd + ": " + Native.lastError());
        }
        return n;
    }

    /** Whether this node registers layouts (false on a standby or a promoted standby). */
    public OliviaDbSystem layoutRegistration(boolean allowed) {
        check(Native.setLayoutRegistration(handle, allowed ? 1 : 0), "layout registration");
        return this;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            Native.close(handle);
        }
    }
}
