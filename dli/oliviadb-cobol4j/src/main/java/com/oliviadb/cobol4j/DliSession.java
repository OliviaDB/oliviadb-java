// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.cobol4j;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.Pcb;
import java.util.Arrays;
import jp.osscons.opensourcecobol.libcobj.data.CobolDataStorage;

/**
 * The scheduled PSB of the program that opensource COBOL 4J runs: one {@link CobolDataStorage} per
 * PCB (what the COBOL program receives in {@code PROCEDURE DIVISION USING}) and the calls that
 * {@link CBLTDLI} makes on the matching {@link Pcb}.
 *
 * <p>The PCB of a call is found by the identity of the storage the program passes: the program must
 * pass the PCB it was given (or a LINKAGE item that is one of them). I/O areas and SSAs are read and
 * written through the storage's backing array: an item of level 01 is exact; the length of an area
 * that is a part of a larger group runs to the end of that group.
 */
public final class DliSession {
    private static DliSession current;

    private final DliProgram program;
    private final CobolDataStorage[] masks;

    private DliSession(DliProgram program) {
        this.program = program;
        int n = program.pcbCount() + 1; // the I/O PCB and the database PCBs
        this.masks = new CobolDataStorage[n];
        for (int i = 0; i < n; i++) {
            masks[i] = new CobolDataStorage(program.pcb(i).mask());
        }
    }

    /** Make {@code program} the one that CALL "CBLTDLI" reaches; its PCBs are {@link #pcbs()}. */
    public static synchronized DliSession install(DliProgram program) {
        current = new DliSession(program);
        return current;
    }

    /** The session {@link CBLTDLI} uses, or an error that says to install one. */
    static synchronized DliSession current() {
        if (current == null) {
            throw new IllegalStateException(
                    "CALL 'CBLTDLI': no PSB is scheduled (start the program with com.oliviadb.cobol4j.Runner)");
        }
        return current;
    }

    /** The PCBs in PSB order, the I/O PCB first when the PSB has one (the {@code USING} list). */
    public CobolDataStorage[] pcbs() {
        return masks.clone();
    }

    private int pcbIndex(CobolDataStorage s) {
        for (int i = 0; i < masks.length; i++) {
            if (masks[i].getRefOfData() == s.getRefOfData() && masks[i].getIndex() == s.getIndex()) {
                return i;
            }
        }
        throw new IllegalStateException("CALL 'CBLTDLI': the second argument is not one of the PCBs of the PSB");
    }

    private static byte[] area(CobolDataStorage s) {
        byte[] ref = s.getRefOfData();
        return Arrays.copyOfRange(ref, s.getIndex(), ref.length);
    }

    private static void copyBack(CobolDataStorage s, byte[] bytes) {
        System.arraycopy(bytes, 0, s.getRefOfData(), s.getIndex(), bytes.length);
    }

    /** CALL 'CBLTDLI' USING function pcb io-area [ssa ...]. The status is in the PCB, as in IMS. */
    synchronized int call(CobolDataStorage[] a) {
        if (a.length < 2) {
            throw new IllegalStateException("CALL 'CBLTDLI': a function code and a PCB are needed");
        }
        int idx = pcbIndex(a[1]);
        Pcb pcb = program.pcb(idx);
        byte[] func = Arrays.copyOf(area(a[0]), 4);
        byte[][] args = new byte[a.length - 2][];
        for (int i = 2; i < a.length; i++) {
            args[i - 2] = area(a[i]);
        }
        if (args.length > 0 && idx > 0) {
            // A database call's I/O area is as long as the database's largest segment; the program's
            // item may run on to the end of its group.
            int max = pcb.ioSize();
            if (max > 0 && args[0].length > max) {
                args[0] = Arrays.copyOf(args[0], max);
            }
        }
        pcb.callArgs(new String(func, java.nio.charset.StandardCharsets.ISO_8859_1), args);
        for (int i = 2; i < a.length; i++) {
            copyBack(a[i], args[i - 2]);
        }
        byte[] mask = pcb.mask();
        copyBack(masks[idx], mask);
        return 0;
    }
}
