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

    /** Returns the trimmed DBD name from bytes 1-8 of the DB PCB mask. */
    public String dbdName() {
        return text(0, 8).trim();
    }

    /** Returns the two-character segment hierarchy level from bytes 9-10 of the DB PCB mask. */
    public String level() {
        return text(8, 2);
    }

    /** Returns the two-character DL/I status code from bytes 11-12 of the PCB mask. */
    public DliStatus status() {
        return new DliStatus(text(10, 2));
    }

    /** Returns the trimmed processing options ({@code PROCOPT}) from bytes 13-16 of the DB PCB mask. */
    public String procopt() {
        return text(12, 4).trim();
    }

    /** Returns the trimmed segment name last retrieved from bytes 21-28 of the DB PCB mask. */
    public String segmentName() {
        return text(20, 8).trim();
    }

    /** Returns the length in bytes of the current key feedback area (bytes 29-32 of the DB PCB mask). */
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

    /** Returns {@link #keyFeedback()} decoded using the program runtime's character set. */
    public String keyFeedbackText() {
        return new String(keyFeedback(), prog.rt.charset);
    }

    /** The mask's bytes (a copy). */
    public byte[] mask() {
        return mask.clone();
    }

    /** The largest I/O area a call on this PCB may touch. */
    public int ioSize() {
        return com.oliviadb.dli.jni.Jni.ioSize(prog.handle, index);
    }

    /**
     * A raw call: function code (e.g. "GU", "GHN"), the I/O area (read and written in
     * place) and SSAs as text; returns the status, never throws for a status.
     */
    public DliStatus call(String func, byte[] ioArea, String... ssas) {
        byte[][] args = new byte[ssas.length + 1][];
        args[0] = ioArea;
        for (int i = 0; i < ssas.length; i++) {
            args[i + 1] = Text.encode(ssas[i], prog.rt.charset);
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

    /**
     * Send one ordered group to the DL/I server (C ABI 17). Either a run of ISRTs, or
     * REPL/DLET followed by GHU/GHN/GHNP. Each member has its own argument areas
     * (I/O area then SSAs, encoded in the program's runtime). The next member executes
     * only after a blank status; there is no implicit commit and no automatic retry.
     *
     * @param statuses space for one raw return code per member (0 blank, positive
     *                 DL/I status, -1 server refusal, -2 abend)
     * @param masks space for one PCB mask per member (each the length of {@link #mask()})
     * @return the number of member results; only their output arrays were written
     */
    public int callGroup(String[] funcs, byte[][][] args, int[] statuses, byte[][] masks) {
        return group(funcs, args, statuses, masks, null, 17);
    }

    /**
     * {@link #callGroup} for a run of ISRTs, one REPL or one DLET, closed by a commit point in the
     * same request (C ABI 18). When every member returned a blank status the server makes the
     * commit point {@link DliProgram#sync()} makes, durable before it answers; when a member
     * stopped the group nothing was committed and the program decides what comes next. After a
     * {@link DliException.LostException} the commit point's outcome is unknown: ask the server,
     * never repeat the group.
     *
     * @return the number of member results; {@code committed[0]} is 1 when the commit point was made
     */
    public int callGroupSync(String[] funcs, byte[][][] args, int[] statuses, byte[][] masks, int[] committed) {
        if (committed.length != 1) {
            throw new IllegalArgumentException("callGroupSync: committed has one element");
        }
        return group(funcs, args, statuses, masks, committed, 18);
    }

    /**
     * Independent reads through distinct database PCBs of one program, sent in one request (C ABI
     * 19, spec {@code dli-programs.md} 3.8). Member {@code i} is {@code funcs[i]} (GU, GN or GNP;
     * no get-hold, no writes) on {@code pcbs[i]} with the areas {@code args[i]} (I/O area
     * first, then SSAs); each PCB's mask is updated as after a single call and {@code statuses[i]}
     * gets the raw return code (0 blank, positive DL/I status, -1 server refusal, -2 abend). The
     * members run in order on the server; the call needs two to 64 members.
     *
     * @return the number of members answered, fewer than sent when the request stopped early
     */
    public static int callReads(Pcb[] pcbs, String[] funcs, byte[][][] args, int[] statuses) {
        int n = pcbs.length;
        if (n < 2 || n > 64 || funcs.length != n || args.length != n || statuses.length != n) {
            throw new IllegalArgumentException("callReads: two to 64 members, one entry per member");
        }
        DliProgram prog = pcbs[0].prog;
        int[] ids = new int[n];
        byte[][] masks = new byte[n][];
        byte[] codes = new byte[4 * n];
        for (int i = 0; i < n; i++) {
            if (pcbs[i].prog != prog) {
                throw new IllegalArgumentException("callReads: the PCBs belong to different programs");
            }
            for (int j = 0; j < i; j++) {
                if (pcbs[j].index == pcbs[i].index) {
                    throw new IllegalArgumentException("callReads: the PCBs must be distinct");
                }
            }
            byte[] code = String.format("%-4s", funcs[i]).getBytes(prog.rt.charset);
            if (code.length != 4) {
                throw new IllegalArgumentException("callReads: expected a four-byte function code");
            }
            System.arraycopy(code, 0, codes, 4 * i, 4);
            ids[i] = pcbs[i].index;
            masks[i] = pcbs[i].mask;
        }
        if (prog.sys.observer != null) {
            throw new IllegalStateException("callReads: use individual calls with a call observer");
        }
        if (com.oliviadb.dli.jni.Jni.abiVersion() < 19) {
            throw new IllegalStateException("callReads requires DL/I C ABI 19");
        }
        int r = com.oliviadb.dli.jni.Jni.callReads(prog.handle, ids, codes, masks, args, statuses);
        OliviaDbSystem.check(r < 0 ? r : 0, "callReads");
        return r;
    }

    private int group(String[] funcs, byte[][][] args, int[] statuses, byte[][] masks, int[] committed, int abi) {
        String who = committed == null ? "callGroup" : "callGroupSync";
        if (prog.sys.observer != null) {
            throw new IllegalStateException(who + ": use individual calls with a call observer");
        }
        if (com.oliviadb.dli.jni.Jni.abiVersion() < abi) {
            throw new IllegalStateException(who + " requires DL/I C ABI " + abi);
        }
        if (funcs.length != args.length || funcs.length == 0 || funcs.length > 4096) {
            throw new IllegalArgumentException(who + ": bad call count");
        }
        byte[] codes = new byte[4 * funcs.length];
        for (int i = 0; i < funcs.length; i++) {
            byte[] code = String.format("%-4s", funcs[i]).getBytes(prog.rt.charset);
            if (code.length != 4) {
                throw new IllegalArgumentException(who + ": expected a four-byte function code");
            }
            System.arraycopy(code, 0, codes, 4 * i, 4);
        }
        int n = committed == null
                ? com.oliviadb.dli.jni.Jni.callGroup(prog.handle, index, codes, mask, args, statuses, masks)
                : com.oliviadb.dli.jni.Jni.callGroupSync(
                        prog.handle, index, codes, mask, args, statuses, masks, committed);
        OliviaDbSystem.check(n < 0 ? n : 0, who);
        return n;
    }

    private Path get(String func, SsaList ssas) {
        byte[] io = new byte[Math.max(ioSize(), 1)];
        DliStatus st = call(func, io, ssas.bytes(prog.rt));
        if (!st.ok()) {
            throw DliException.of(st, func + " on PCB " + index);
        }
        return new Path(this, segmentName(), io);
    }

    /** Executes {@code GU} (Get Unique) with {@code ssas}; throws {@link DliException} on non-blank status. */
    public Path getUnique(SsaList ssas) {
        return get("GU", ssas);
    }

    /** Executes {@code GHU} (Get Hold Unique) with {@code ssas}; throws {@link DliException} on non-blank status. */
    public Path getHoldUnique(SsaList ssas) {
        return get("GHU", ssas);
    }

    /** Executes {@code GN} (Get Next) with {@code ssas}; throws {@link DliException} on non-blank status. */
    public Path getNext(SsaList ssas) {
        return get("GN", ssas);
    }

    /** Executes an unqualified {@code GN} (Get Next); throws {@link DliException} on non-blank status. */
    public Path getNext() {
        return get("GN", SsaList.none());
    }

    /** Executes {@code GHN} (Get Hold Next) with {@code ssas}; throws {@link DliException} on non-blank status. */
    public Path getHoldNext(SsaList ssas) {
        return get("GHN", ssas);
    }

    /** Executes {@code GNP} (Get Next within Parent) with {@code ssas}; throws {@link DliException} on non-blank status. */
    public Path getNextWithinParent(SsaList ssas) {
        return get("GNP", ssas);
    }

    /** Executes {@code GHNP} (Get Hold Next within Parent) with {@code ssas}; throws {@link DliException} on non-blank status. */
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
