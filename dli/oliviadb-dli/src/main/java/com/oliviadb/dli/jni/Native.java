// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.jni;

/**
 * The JNI binding of OliviaDB's DL/I C ABI (library {@code oliviadb_dli_jni}, crate oliviadb-dli-jni). One
 * native method per C ABI call; handles are the C pointers. The library is loaded, in order, from the
 * file the system property {@code oliviadb.jni.lib} names, the file the environment variable
 * {@code OLIVIADB_JNI_LIB} names, the copy this jar carries for the platform ({@code
 * /native/<os>-<arch>/}, written to a temporary file first; see {@link NativeLoader}), or the
 * library path ({@code System.loadLibrary}). Package-private: the binding calls it through {@link Jni},
 * whose handles cannot be made up (security review SEC-10).
 */
final class Native {
    private Native() {}

    static {
        NativeLoader.load();
    }

    static native int abiVersion();

    static native String lastError();

    static native long open(String dir, int sync);

    /** C ABI 14: a system bound to a DL/I server (oliviadb_connect); options a JSON object. */
    static native long connect(String address, String options);

    static native int isRemote(long sys);

    static native int outcome(long sys);

    /** C ABI 24: 1 committed, 0 not, negative on error. */
    static native int programOutcome(long sys, long program);

    static native void close(long sys);

    static native int define(long sys, String source);

    static native int loadLibrary(long sys, String dir);

    static native int mapDatabase(long sys, String dbd, String path);

    static native int setDd(long sys, String dd, String dataset);

    static native int datasetWriteV(long sys, String name, byte[] data);

    static native long datasetReadV(long sys, String name, byte[] buf);

    static native int definePartitions(long sys, String text, int runtime);

    static native long schedule(long sys, String psb, int runtime);

    static native long scheduleAt(long sys, String psb, int runtime, long version);

    static native long scheduleBatch(long sys, String psb, int runtime, boolean bko, boolean diskLog);

    static native int pcbCount(long prog);

    static native int maskLen(long prog, int pcb);

    static native int ioSize(long prog, int pcb);

    /** C ABI 23. */
    static native long programId(long prog);

    /** C ABI 23: the number of blocking programs, the first of them in {@code ids}; -1 on error. */
    static native int waitingFor(long prog, long[] ids);

    static native int maskInit(long prog, int pcb, byte[] mask);
    /** One call: status as (c1 << 8) | c2, 0 for blank, -1 error, -2 abend, -3 wait. */
    static native int call(long prog, int pcb, byte[] func, byte[] mask, byte[][] args);

    static native int callGroup(
            long prog, int pcb, byte[] funcs, byte[] mask, byte[][][] args, int[] statuses, byte[][] masks);

    /** As {@link #callGroup}, closed by a commit point; {@code committed[0]} is 1 when it was made. */
    static native int callGroupSync(
            long prog,
            int pcb,
            byte[] funcs,
            byte[] mask,
            byte[][][] args,
            int[] statuses,
            byte[][] masks,
            int[] committed);

    /** Independent reads through distinct database PCBs in one request (C ABI 19). */
    static native int callReads(long prog, int[] pcbs, byte[] funcs, byte[][] masks, byte[][][] args, int[] statuses);

    static native int sync(long prog);

    static native int backout(long prog);

    static native int terminate(long prog);

    static native void abort(long prog);

    static native String abendCode(long prog);

    static native int setOnline(long sys, int on);

    static native long versionAt(long sys, String dbd, long time);

    static native int setHaldbControl(long sys, String text);

    /** C ABI 15: OliviaDB's own randomizing module OLVHASH1 under a module name ("*": every other). */
    static native int registerOlvhash1(long sys, String name);
    /** ABI 6: layouts. */
    static native long registerLayout(long sys, String dbd, String json);

    static native int setSegmentLayout(long sys, String program, String dbd, String segment, int number);

    static native int setLayoutRegistration(long sys, int allowed);

    static native int setProgramName(long prog, String name);

    static native int setWriteLayout(long prog, String segment, int layout, int variant);

    static native long callLayout(long prog, int pcb, String json, int variant);

    static native long exportJson(long sys, String dbd, long version, String path);

    /**
     * C ABI 20: replace the content of database {@code dbd} with the segments, name and image each,
     * in hierarchic sequence ({@code checkOnly} non-zero: validate only); the segment count, or -1.
     */
    static native long replaceRecords(
            long sys, String dbd, String[] segments, byte[][] images, int runtime, int checkOnly);

    /** C ABI 20: the committed segments in hierarchic sequence as name ({@code String}), image ({@code byte[]}), ...; null on failure. */
    static native Object[] exportRecords(long sys, String dbd);

    /** {@code oliviadb_export}: database {@code dbd} to the unload file {@code path}; the segment count, or -1. */
    static native long exportDatabase(long sys, String dbd, String path);

    /** {@code oliviadb_import}: the unload file {@code path} into database {@code dbd}; the segment count, or -1. */
    static native long importDatabase(long sys, String dbd, String path, int runtime);

    /** {@code oliviadb_load_hd_unload}: an HD Reorganization Unload data set (records with RDWs) into {@code dbd}; the segment count, or -1. */
    static native long loadHdUnload(long sys, String dbd, byte[] data, int runtime);
}
