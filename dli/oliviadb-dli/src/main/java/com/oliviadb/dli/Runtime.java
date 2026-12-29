// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.nio.charset.Charset;

/** How the program's storage represents characters and binary numbers. */
public enum Runtime {
    /** EBCDIC (code page 037), big-endian binary: data byte for byte as on the source system. */
    EBCDIC(0, Charset.forName("IBM037"), true),
    /** ASCII (ISO-8859-1), big-endian binary. */
    ASCII_BE(1, Charset.forName("ISO-8859-1"), true),
    /** ASCII (ISO-8859-1), little-endian binary. */
    ASCII_LE(2, Charset.forName("ISO-8859-1"), false);

    final int code;
    /** Character set used for text fields and SSA names under this runtime. */
    public final Charset charset;
    /** Whether binary integer fields are encoded big-endian ({@code true}) or little-endian ({@code false}). */
    public final boolean bigEndian;

    Runtime(int code, Charset charset, boolean bigEndian) {
        this.code = code;
        this.charset = charset;
        this.bigEndian = bigEndian;
    }
}
