// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.nio.charset.Charset;

/** How the program's storage represents characters and binary numbers. */
public enum Runtime {
    /** EBCDIC (code page 037), big-endian binary: data byte for byte as on the source system. */
    EBCDIC(0, Charset.forName("IBM037"), true),
    ASCII_BE(1, Charset.forName("ISO-8859-1"), true),
    ASCII_LE(2, Charset.forName("ISO-8859-1"), false);

    final int code;
    public final Charset charset;
    public final boolean bigEndian;

    Runtime(int code, Charset charset, boolean bigEndian) {
        this.code = code;
        this.charset = charset;
        this.bigEndian = bigEndian;
    }
}
