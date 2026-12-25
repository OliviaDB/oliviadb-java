// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.jni;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Finds and loads liboliviadb_dli_jni (see {@link Native} for the order). */
public final class NativeLoader {
    private NativeLoader() {}

    /** How the library was found: "property", "environment", "jar" or "library path". */
    private static volatile String source;

    /** The platform directory of the jar's copies: linux-x86_64, linux-aarch64, macos-aarch64, macos-x86_64. */
    public static String platform() {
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

    /** The library's file name on this platform. */
    public static String fileName() {
        return platform().startsWith("macos") ? "liboliviadb_dli_jni.dylib" : "liboliviadb_dli_jni.so";
    }

    /** Where the loaded library came from (after the first use of {@link Native}). */
    public static String source() {
        return source;
    }

    static synchronized void load() {
        if (source != null) {
            return;
        }
        String prop = System.getProperty("oliviadb.jni.lib");
        if (prop != null && !prop.isEmpty()) {
            System.load(prop);
            source = "property";
            return;
        }
        String env = System.getenv("OLIVIADB_JNI_LIB");
        if (env != null && !env.isEmpty()) {
            System.load(env);
            source = "environment";
            return;
        }
        String res = "/native/" + platform() + "/" + fileName();
        try (InputStream in = NativeLoader.class.getResourceAsStream(res)) {
            if (in != null) {
                Path dir = Files.createTempDirectory("oliviadb-dli-");
                Path file = dir.resolve(fileName());
                Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                file.toFile().deleteOnExit();
                dir.toFile().deleteOnExit();
                try {
                    System.load(file.toAbsolutePath().toString());
                } catch (UnsatisfiedLinkError e) {
                    throw explained(e);
                }
                source = "jar";
                return;
            }
        } catch (IOException e) {
            throw new UnsatisfiedLinkError("oliviadb_dli_jni: cannot write the jar's copy " + res + ": " + e);
        }
        try {
            System.loadLibrary("oliviadb_dli_jni");
            source = "library path";
        } catch (UnsatisfiedLinkError e) {
            throw new UnsatisfiedLinkError("oliviadb_dli_jni: this jar has no copy for " + platform()
                    + " and none is on the library path; set OLIVIADB_JNI_LIB to the file (" + e.getMessage() + ")");
        }
    }
    /** What musl's loader says about a glibc library is answered with where to go (OliviaDB/oliviadb#943). */
    static UnsatisfiedLinkError explained(UnsatisfiedLinkError e) {
        String why = String.valueOf(e.getMessage());
        if (!why.contains("Error loading shared library ld-linux") && !why.contains("Error relocating ")) {
            return e;
        }
        UnsatisfiedLinkError explained = new UnsatisfiedLinkError(
                "com.oliviadb:oliviadb-dli carries no library for this C library (musl, as on Alpine). It has libraries for Linux x86_64 and aarch64 with glibc 2.28 or later and for macOS arm64 and x86_64. On musl, use a glibc-based image (Debian, Ubuntu, UBI), or run the OliviaDB server (container image ghcr.io/oliviadb/oliviadb) and reach it with a network client. "
                        + why);
        explained.initCause(e);
        return explained;
    }
}
