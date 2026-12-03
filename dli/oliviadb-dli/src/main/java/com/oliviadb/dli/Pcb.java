// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * A PCB of a scheduled program and its mask, as the program sees it (database PCB:
 * DBD name, level, status, processing options, segment name, key feedback length and
 * area). Calls come in two forms: {@link #call} returns the status (raw, as a ported
 * program checks it), and the typed methods ({@link #getUnique}, ...) throw
 * {@link DliException} on anything but blank.
 */
public final class Pcb {
    final DliProgram prog;
    final int index;
    final byte[] mask;

    Pcb(DliProgram prog, int index, byte[] mask) {
        this.prog = prog;
        this.index = index;
        this.mask = mask;
    }

    private String text(int off, int len) {
        return new String(mask, off, len, prog.rt.charset);
    }

    public String dbdName() {
        return text(0, 8).trim();
    }

    public String level() {
        return text(8, 2);
    }

    public DliStatus status() {
        return new DliStatus(text(10, 2));
    }

    public String procopt() {
        return text(12, 4).trim();
    }

    public String segmentName() {
        return text(20, 8).trim();
    }

    public int keyFeedbackLength() {
        return ByteBuffer.wrap(mask, 28, 4)
                .order(prog.rt.bigEndian ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN)
                .getInt();
    }

    /** The key feedback area's used part. */
    public byte[] keyFeedback() {
        int n = Math.min(Math.max(keyFeedbackLength(), 0), mask.length - 36);
        return Arrays.copyOfRange(mask, 36, 36 + n);
    }

    public String keyFeedbackText() {
        return new String(keyFeedback(), prog.rt.charset);
    }

    /** The mask's bytes (a copy). */
    public byte[] mask() {
        return mask.clone();
    }

    /** The largest I/O area a call on this PCB may touch. */
    public int ioSize() {
        return com.oliviadb.dli.jni.Native.ioSize(prog.handle, index);
    }

    /**
     * A raw call: function code (e.g. "GU", "GHN"), the I/O area (read and written in
     * place) and SSAs as text; returns the status, never throws for a status.
     */
    public DliStatus call(String func, byte[] ioArea, String... ssas) {
        byte[][] args = new byte[ssas.length + 1][];
        args[0] = ioArea;
        for (int i = 0; i < ssas.length; i++) {
            args[i + 1] = ssas[i].getBytes(prog.rt.charset);
        }
        return DliStatus.of(prog.call(index, String.format("%-4s", func).getBytes(prog.rt.charset), mask, args));
    }

    /** A raw call without SSAs (unqualified GN, REPL, DLET). */
    public DliStatus call(String func, byte[] ioArea) {
        return call(func, ioArea, new byte[0][]);
    }

    /** A raw call with SSAs given as program bytes (qualifications with binary or packed values). */
    public DliStatus call(String func, byte[] ioArea, byte[]... ssas) {
        byte[][] args = new byte[ssas.length + 1][];
        args[0] = ioArea;
        System.arraycopy(ssas, 0, args, 1, ssas.length);
        return DliStatus.of(prog.call(index, String.format("%-4s", func).getBytes(prog.rt.charset), mask, args));
    }

    /** A raw call with the arguments after the PCB exactly as a program passes them (system
     * service calls: CHKP io-length, io-area, area-length, area; SETS io-area, token; ...). */
    public DliStatus callArgs(String func, byte[]... args) {
        return DliStatus.of(prog.call(index, String.format("%-4s", func).getBytes(prog.rt.charset), mask, args));
    }

    private Path get(String func, SsaList ssas) {
        byte[] io = new byte[Math.max(ioSize(), 1)];
        DliStatus st = call(func, io, ssas.bytes(prog.rt));
        if (!st.ok()) {
            throw DliException.of(st, func + " on PCB " + index);
        }
        return new Path(this, segmentName(), io);
    }

    public Path getUnique(SsaList ssas) {
        return get("GU", ssas);
    }

    public Path getHoldUnique(SsaList ssas) {
        return get("GHU", ssas);
    }

    public Path getNext(SsaList ssas) {
        return get("GN", ssas);
    }

    public Path getNext() {
        return get("GN", SsaList.none());
    }

    public Path getHoldNext(SsaList ssas) {
        return get("GHN", ssas);
    }

    public Path getNextWithinParent(SsaList ssas) {
        return get("GNP", ssas);
    }

    public Path getHoldNextWithinParent(SsaList ssas) {
        return get("GHNP", ssas);
    }

    private void update(String func, byte[] io, SsaList ssas) {
        DliStatus st = call(func, io, ssas.bytes(prog.rt));
        if (!st.ok()) {
            throw DliException.of(st, func + " on PCB " + index);
        }
    }

    /** ISRT of a segment's bytes under the position the SSAs give. */
    public void insert(byte[] segment, SsaList ssas) {
        update("ISRT", segment.clone(), ssas);
    }

    /** REPL of the segment the last get hold returned. */
    public void replace(byte[] segment) {
        update("REPL", segment.clone(), SsaList.none());
    }

    /** DLET of the segment the last get hold returned. */
    public void delete(byte[] segment) {
        update("DLET", segment.clone(), SsaList.none());
    }
}
