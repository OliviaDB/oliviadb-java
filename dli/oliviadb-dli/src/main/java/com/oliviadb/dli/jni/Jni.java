// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.jni;

import java.util.Objects;

/**
 * The calls of OliviaDB's DL/I C ABI for this binding's classes ({@code com.oliviadb.dli}), over the
 * package-private {@link Native}. A system and a program are opaque handles ({@link Sys}, {@link
 * Prog}) that only these calls make: no caller can pass a made-up or stale pointer as a {@code long}
 * (security review SEC-10; the library also checks every handle against its registry, so a
 * closed one is refused). Applications use {@code OliviaDbSystem} and {@code DliProgram} instead.
 * Each method is the C ABI call of the same name ({@code oliviadb_dli.h}); a call that returns a
 * handle returns {@code null} where the C call returns 0 ({@link #lastError} says why).
 *
 * @hidden
 */
public final class Jni {
    private Jni() {}

    /** An open system (a store, or a binding to a DL/I server). */
    public static final class Sys {
        private final long raw;

        private Sys(long raw) {
            this.raw = raw;
        }

        @Override
        public String toString() {
            return "Sys";
        }
    }

    /** A scheduled program. */
    public static final class Prog {
        private final long raw;

        private Prog(long raw) {
            this.raw = raw;
        }

        @Override
        public String toString() {
            return "Prog";
        }
    }

    private static long raw(Sys s) {
        return Objects.requireNonNull(s, "system").raw;
    }

    private static long raw(Prog p) {
        return Objects.requireNonNull(p, "program").raw;
    }

    public static int abiVersion() {
        return Native.abiVersion();
    }

    public static String lastError() {
        return Native.lastError();
    }

    public static Sys open(String dir, int sync) {
        long h = Native.open(dir, sync);
        return h == 0 ? null : new Sys(h);
    }

    public static Sys connect(String address, String options) {
        long h = Native.connect(address, options);
        return h == 0 ? null : new Sys(h);
    }

    public static int isRemote(Sys sys) {
        return Native.isRemote(raw(sys));
    }

    public static int outcome(Sys sys) {
        return Native.outcome(raw(sys));
    }

    public static int programOutcome(Sys sys, long program) {
        return Native.programOutcome(raw(sys), program);
    }

    public static void close(Sys sys) {
        Native.close(raw(sys));
    }

    public static int define(Sys sys, String source) {
        return Native.define(raw(sys), source);
    }

    public static int loadLibrary(Sys sys, String dir) {
        return Native.loadLibrary(raw(sys), dir);
    }

    public static int mapDatabase(Sys sys, String dbd, String path) {
        return Native.mapDatabase(raw(sys), dbd, path);
    }

    public static int setDd(Sys sys, String dd, String dataset) {
        return Native.setDd(raw(sys), dd, dataset);
    }

    public static int datasetWriteV(Sys sys, String name, byte[] data) {
        return Native.datasetWriteV(raw(sys), name, data);
    }

    public static long datasetReadV(Sys sys, String name, byte[] buf) {
        return Native.datasetReadV(raw(sys), name, buf);
    }

    public static int definePartitions(Sys sys, String text, int runtime) {
        return Native.definePartitions(raw(sys), text, runtime);
    }

    public static Prog schedule(Sys sys, String psb, int runtime) {
        long h = Native.schedule(raw(sys), psb, runtime);
        return h == 0 ? null : new Prog(h);
    }

    public static Prog scheduleAt(Sys sys, String psb, int runtime, long version) {
        long h = Native.scheduleAt(raw(sys), psb, runtime, version);
        return h == 0 ? null : new Prog(h);
    }

    public static Prog scheduleBatch(Sys sys, String psb, int runtime, boolean bko, boolean diskLog) {
        long h = Native.scheduleBatch(raw(sys), psb, runtime, bko, diskLog);
        return h == 0 ? null : new Prog(h);
    }

    public static int pcbCount(Prog prog) {
        return Native.pcbCount(raw(prog));
    }

    public static int maskLen(Prog prog, int pcb) {
        return Native.maskLen(raw(prog), pcb);
    }

    public static long programId(Prog prog) {
        return Native.programId(raw(prog));
    }

    public static int waitingFor(Prog prog, long[] ids) {
        return Native.waitingFor(raw(prog), ids);
    }

    public static int ioSize(Prog prog, int pcb) {
        return Native.ioSize(raw(prog), pcb);
    }

    public static int maskInit(Prog prog, int pcb, byte[] mask) {
        return Native.maskInit(raw(prog), pcb, mask);
    }

    public static int call(Prog prog, int pcb, byte[] func, byte[] mask, byte[][] args) {
        return Native.call(raw(prog), pcb, func, mask, args);
    }

    public static int callGroup(
            Prog prog, int pcb, byte[] funcs, byte[] mask, byte[][][] args, int[] statuses, byte[][] masks) {
        return Native.callGroup(raw(prog), pcb, funcs, mask, args, statuses, masks);
    }

    public static int callGroupSync(
            Prog prog,
            int pcb,
            byte[] funcs,
            byte[] mask,
            byte[][][] args,
            int[] statuses,
            byte[][] masks,
            int[] committed) {
        return Native.callGroupSync(raw(prog), pcb, funcs, mask, args, statuses, masks, committed);
    }

    public static int callReads(Prog prog, int[] pcbs, byte[] funcs, byte[][] masks, byte[][][] args, int[] statuses) {
        return Native.callReads(raw(prog), pcbs, funcs, masks, args, statuses);
    }

    public static int sync(Prog prog) {
        return Native.sync(raw(prog));
    }

    public static int backout(Prog prog) {
        return Native.backout(raw(prog));
    }

    public static int terminate(Prog prog) {
        return Native.terminate(raw(prog));
    }

    public static void abort(Prog prog) {
        Native.abort(raw(prog));
    }

    public static String abendCode(Prog prog) {
        return Native.abendCode(raw(prog));
    }

    public static int setOnline(Sys sys, int on) {
        return Native.setOnline(raw(sys), on);
    }

    public static long versionAt(Sys sys, String dbd, long time) {
        return Native.versionAt(raw(sys), dbd, time);
    }

    public static int setHaldbControl(Sys sys, String text) {
        return Native.setHaldbControl(raw(sys), text);
    }

    public static int registerOlvhash1(Sys sys, String name) {
        return Native.registerOlvhash1(raw(sys), name);
    }

    public static long registerLayout(Sys sys, String dbd, String json) {
        return Native.registerLayout(raw(sys), dbd, json);
    }

    public static int setSegmentLayout(Sys sys, String program, String dbd, String segment, int number) {
        return Native.setSegmentLayout(raw(sys), program, dbd, segment, number);
    }

    public static int setLayoutRegistration(Sys sys, int allowed) {
        return Native.setLayoutRegistration(raw(sys), allowed);
    }

    public static int setProgramName(Prog prog, String name) {
        return Native.setProgramName(raw(prog), name);
    }

    public static int setWriteLayout(Prog prog, String segment, int layout, int variant) {
        return Native.setWriteLayout(raw(prog), segment, layout, variant);
    }

    public static long callLayout(Prog prog, int pcb, String json, int variant) {
        return Native.callLayout(raw(prog), pcb, json, variant);
    }

    public static long exportJson(Sys sys, String dbd, long version, String path) {
        return Native.exportJson(raw(sys), dbd, version, path);
    }

    public static long replaceRecords(
            Sys sys, String dbd, String[] segments, byte[][] images, int runtime, int checkOnly) {
        return Native.replaceRecords(raw(sys), dbd, segments, images, runtime, checkOnly);
    }

    public static Object[] exportRecords(Sys sys, String dbd) {
        return Native.exportRecords(raw(sys), dbd);
    }

    public static long exportDatabase(Sys sys, String dbd, String path) {
        return Native.exportDatabase(raw(sys), dbd, path);
    }

    public static long importDatabase(Sys sys, String dbd, String path, int runtime) {
        return Native.importDatabase(raw(sys), dbd, path, runtime);
    }

    public static long loadHdUnload(Sys sys, String dbd, byte[] data, int runtime) {
        return Native.loadHdUnload(raw(sys), dbd, data, runtime);
    }
}
