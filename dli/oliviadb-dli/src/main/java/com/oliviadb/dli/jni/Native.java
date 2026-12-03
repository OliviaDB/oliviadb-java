// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.jni;

/**
 * The JNI binding of OliviaDB's DL/I C ABI (library {@code oliviadb_dli_jni}, crate oliviadb-dli-jni). One
 * native method per C ABI call; handles are the C pointers. The library is loaded, in order, from the
 * file the system property {@code oliviadb.jni.lib} names, the file the environment variable
 * {@code OLIVIADB_JNI_LIB} names, the copy this jar carries for the platform ({@code
 * /native/<os>-<arch>/}, written to a temporary file first; see {@link NativeLoader}), or the
 * library path ({@code System.loadLibrary}).
 */
public final class Native {
    private Native() {}

    static {
        NativeLoader.load();
    }

    public static native int abiVersion();

    public static native String lastError();

    public static native long open(String dir, int sync);

    /** C ABI 14: a system bound to a DL/I server (oliviadb_connect); options a JSON object. */
    public static native long connect(String address, String options);

    public static native int isRemote(long sys);

    public static native int outcome(long sys);

    public static native void close(long sys);

    public static native int define(long sys, String source);

    public static native int loadLibrary(long sys, String dir);

    public static native int mapDatabase(long sys, String dbd, String path);

    public static native int definePartitions(long sys, String text, int runtime);

    public static native long schedule(long sys, String psb, int runtime);

    public static native long scheduleAt(long sys, String psb, int runtime, long version);

    public static native long scheduleBatch(long sys, String psb, int runtime, boolean bko, boolean diskLog);

    public static native int pcbCount(long prog);

    public static native int maskLen(long prog, int pcb);

    public static native int ioSize(long prog, int pcb);

    public static native int maskInit(long prog, int pcb, byte[] mask);
    /** One call: status as (c1 << 8) | c2, 0 for blank, -1 error, -2 abend, -3 wait. */
    public static native int call(long prog, int pcb, byte[] func, byte[] mask, byte[][] args);

    public static native int sync(long prog);

    public static native int backout(long prog);

    public static native int terminate(long prog);

    public static native void abort(long prog);

    public static native String abendCode(long prog);

    public static native int setOnline(long sys, int on);

    public static native long versionAt(long sys, String dbd, long time);

    public static native int setHaldbControl(long sys, String text);
    /** ABI 6: layouts. */
    public static native long registerLayout(long sys, String dbd, String json);

    public static native int setSegmentLayout(long sys, String program, String dbd, String segment, int number);

    public static native int setLayoutRegistration(long sys, int allowed);

    public static native int setProgramName(long prog, String name);

    public static native int setWriteLayout(long prog, String segment, int layout, int variant);

    public static native long exportJson(long sys, String dbd, long version, String path);
}
