// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * The JNI binding of the embedded aggregates C ABI ({@code liboliviadb_embedded_jni}). Each method is one
 * C ABI call; a failure gives 0, -1 or null and {@link #lastError()} (of the calling thread) says why.
 * The library is searched in this order: the system property {@code oliviadb.embedded.lib}, the
 * environment variable {@code OLIVIADB_EMBEDDED_LIB} (a file), the copy of this jar for the platform
 * ({@code /native/<os>-<arch>/}), the Java library path.
 */
final class Native {
    private Native() {}

    /** The C ABI version this binding was written for. */
    static final int ABI_VERSION = 2;

    static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String o = os.startsWith("mac") || os.startsWith("darwin") ? "macos" : os.startsWith("linux") ? "linux" : os;
        String a = switch (arch) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> arch;
        };
        return o + "-" + a;
    }

    static String fileName() {
        return platform().startsWith("macos") ? "liboliviadb_embedded_jni.dylib" : "liboliviadb_embedded_jni.so";
    }

    private static volatile String source;

    /** Where the loaded library came from: "property", "environment", "jar" or "library path". */
    static String source() {
        return source;
    }

    /** Loads the library once; an {@link UnsatisfiedLinkError} says what was tried. */
    static synchronized void load() {
        if (source != null) {
            return;
        }
        String prop = System.getProperty("oliviadb.embedded.lib");
        if (prop != null && !prop.isEmpty()) {
            System.load(prop);
            source = "property";
        } else if (System.getenv("OLIVIADB_EMBEDDED_LIB") != null
                && !System.getenv("OLIVIADB_EMBEDDED_LIB").isEmpty()) {
            System.load(System.getenv("OLIVIADB_EMBEDDED_LIB"));
            source = "environment";
        } else {
            loadFromJarOrPath();
        }
        int v = abiVersion();
        if (v != ABI_VERSION) {
            throw new UnsatisfiedLinkError(
                    "oliviadb_embedded_jni: the library has C ABI version " + v + ", this jar wants " + ABI_VERSION);
        }
    }

    private static void loadFromJarOrPath() {
        String res = "/native/" + platform() + "/" + fileName();
        try (InputStream in = Native.class.getResourceAsStream(res)) {
            if (in != null) {
                // Not "oliviadb-embedded-<n>": that is the prefix of the stores' directories (OliviaDB/oliviadb#622).
                Path dir = Files.createTempDirectory("oliviadb-embedded-lib-");
                Path file = dir.resolve(fileName());
                Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                // deleteOnExit runs in reverse order: the directory is registered first, so that the file
                // is deleted before it and the directory is empty by then
                dir.toFile().deleteOnExit();
                file.toFile().deleteOnExit();
                try {
                    System.load(file.toAbsolutePath().toString());
                } catch (UnsatisfiedLinkError e) {
                    throw explained(e);
                }
                source = "jar";
                return;
            }
        } catch (IOException e) {
            throw new UnsatisfiedLinkError("oliviadb_embedded_jni: cannot write the jar's copy " + res + ": " + e);
        }
        try {
            System.loadLibrary("oliviadb_embedded_jni");
            source = "library path";
        } catch (UnsatisfiedLinkError e) {
            throw new UnsatisfiedLinkError("oliviadb_embedded_jni: this jar has no copy for " + platform()
                    + " and none is on the library path; set OLIVIADB_EMBEDDED_LIB to the file (" + e.getMessage()
                    + ")");
        }
    }

    static native int abiVersion();

    /** The message of the last failed call on this thread. */
    static native String lastError();

    /** Opens a store for the schema source: its handle, or 0. */
    static native long open(String schema);

    /** Opens the database in a directory: its handle, or 0. Mode and durability as in the C header. */
    static native long openAt(String dir, String schema, int mode, int durability);

    /** Closes the database, waiting for the calls in progress, and forgets the handle: 0, or -1. */
    static native int shutdown(long handle);

    /** 0, or -1. */
    static native int backup(long handle, String out);

    /** 0, or -1. */
    static native int restore(String backup, String dir);

    /** 0 released, 1 nothing may be released yet ({@link #lastError()} says why), -1 failed. */
    static native int releaseHistory(long handle);

    /** {@link #request} with the admin scope. */
    static native String adminRequest(
            long handle, String tenant, String principal, String method, String path, String body, int[] status);

    /** A tenant no request has used, or null. */
    static native String freshTenant(long handle);

    /**
     * One request: the answer's text, with the HTTP status in {@code status[0]}; null when the call
     * itself failed. {@code body} may be null.
     */
    static native String request(
            long handle, String tenant, String principal, String method, String path, String body, int[] status);

    /** Loads NDJSON operations: their number, or -1. */
    static native long loadNdjson(long handle, String tenant, String principal, String text);

    /** Closes the store and removes its files; closing twice does nothing. */
    static native void close(long handle);
    /** What musl's loader says about a glibc library is answered with where to go (OliviaDB/oliviadb#943). */
    static UnsatisfiedLinkError explained(UnsatisfiedLinkError e) {
        String why = String.valueOf(e.getMessage());
        if (!why.contains("Error loading shared library ld-linux") && !why.contains("Error relocating ")) {
            return e;
        }
        UnsatisfiedLinkError explained = new UnsatisfiedLinkError(
                "com.oliviadb:oliviadb-embedded carries no library for this C library (musl, as on Alpine). It has libraries for Linux x86_64 and aarch64 with glibc 2.28 or later and for macOS arm64 and x86_64. On musl, use a glibc-based image (Debian, Ubuntu, UBI), or run the OliviaDB server (container image ghcr.io/oliviadb/oliviadb) and reach it with a network client. "
                        + why);
        explained.initCause(e);
        return explained;
    }
}
