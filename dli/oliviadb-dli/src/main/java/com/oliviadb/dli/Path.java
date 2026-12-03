// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.Arrays;

/** The result of a get call: the segment (or path) bytes the call returned. */
public final class Path {
    private final Pcb pcb;
    private final String segment;
    private final byte[] io;

    Path(Pcb pcb, String segment, byte[] io) {
        this.pcb = pcb;
        this.segment = segment;
        this.io = io;
    }

    /** The segment name the PCB reported. */
    public String segment() {
        return segment;
    }

    /** The I/O area as the call left it. */
    public byte[] bytes() {
        return io.clone();
    }

    /** Bytes [offset, offset + length) of the I/O area. */
    public byte[] bytes(int offset, int length) {
        return Arrays.copyOfRange(io, offset, offset + length);
    }

    /** Character data of the I/O area in the program's character set. */
    public String text(int offset, int length) {
        return new String(io, offset, length, pcb.prog.rt.charset);
    }

    /** The key feedback when the call returned. */
    public String keyFeedback() {
        return pcb.keyFeedbackText();
    }
}
