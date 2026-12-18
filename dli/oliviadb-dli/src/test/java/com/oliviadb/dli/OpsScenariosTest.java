// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * IMS operational scenarios (OliviaDB/oliviadb#370) through this API: the scenarios of the core's
 * {@code tests/c/ops_scenarios.c} and its engine tests, at two sizes eight times apart: a load that
 * looks up the root it inserted and the one before, a walk of every segment, and the delete of a key
 * range followed by reads and an insert into the gap. Statuses are those of the IBM IMS Application
 * Programming APIs manual (GU, GN, ISRT, DLET: a deleted segment is not found, GE; GN ends with GB).
 * One line per scenario and size is printed.
 */
class OpsScenariosTest {
    static final String DBD = """
                     DBD   NAME=PARTDB,ACCESS=(HIDAM,VSAM)
                     SEGM  NAME=PART,PARENT=0,BYTES=20
                     FIELD NAME=(PARTKEY,SEQ,U),BYTES=8,START=1,TYPE=C
                     SEGM  NAME=ITEM,PARENT=PART,BYTES=20
                     FIELD NAME=(IKEY,SEQ,U),BYTES=8,START=1,TYPE=C
                     DBDGEN
                     FINISH
                     END
            """;
    static final String PSB = """
                     PCB   TYPE=DB,DBDNAME=PARTDB,PROCOPT=A,KEYLEN=16
                     SENSEG NAME=PART,PARENT=0
                     SENSEG NAME=ITEM,PARENT=PART
                     PSBGEN LANG=COBOL,PSBNAME=PARTPSB,CMPAT=YES
                     END
            """;
    static final String PART = "PART     ";
    static final String ITEM = "ITEM     ";

    static String ssa(int i) {
        return String.format("PART    (PARTKEY  =P%07d)", i);
    }

    static byte[] io(String text) {
        byte[] b = new byte[64];
        Arrays.fill(b, (byte) ' ');
        byte[] t = text.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        System.arraycopy(t, 0, b, 0, t.length);
        return b;
    }

    static void insertRoot(Pcb pcb, int i, int items) {
        assertEquals(DliStatus.OK, pcb.call("ISRT", io(String.format("P%07d", i)), PART));
        for (int k = 0; k < items; k++) {
            assertEquals(DliStatus.OK, pcb.call("ISRT", io(String.format("I%07d", k)), ssa(i), ITEM));
        }
    }

    static int walk(Pcb pcb) {
        byte[] buf = io("");
        assertEquals(DliStatus.OK, pcb.call("GU", buf, PART));
        int n = 1;
        while (true) {
            DliStatus st = pcb.call("GN", buf);
            if ("GB".equals(st.code())) {
                return n;
            }
            assertEquals(true, st.ok() || "GA".equals(st.code()) || "GK".equals(st.code()), st.toString());
            n++;
        }
    }

    static void report(String name, int n, long t0) {
        System.out.printf("scenario %-22s size %5d  time %8.1f ms%n", name, n, (System.nanoTime() - t0) / 1e6);
    }

    @Test
    void scenarios(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir, false)) {
            sys.define(DBD).define(PSB);
            for (int n : new int[] {200, 1600}) {
                try (DliProgram p = sys.schedule("PARTPSB", Runtime.ASCII_BE)) {
                    Pcb pcb = p.pcb(1);
                    byte[] buf = io("");
                    long t = System.nanoTime();
                    for (int i = 0; i < n; i++) {
                        insertRoot(pcb, i, 2);
                        if (i > 0) {
                            assertEquals(DliStatus.OK, pcb.call("GU", buf, ssa(i - 1)));
                        }
                        assertEquals(DliStatus.OK, pcb.call("GU", buf, ssa(i)));
                    }
                    report("load with lookups", n, t);
                    t = System.nanoTime();
                    assertEquals(3 * n, walk(pcb));
                    report("walk", n, t);
                    t = System.nanoTime();
                    int lo = n / 4;
                    int hi = n / 2;
                    for (int i = lo; i < hi; i++) {
                        assertEquals(DliStatus.OK, pcb.call("GHU", buf, ssa(i)));
                        assertEquals(DliStatus.OK, pcb.call("DLET", buf));
                    }
                    assertEquals("GE", pcb.call("GU", buf, ssa(lo)).code());
                    assertEquals(DliStatus.OK, pcb.call("GU", buf, ssa(hi)));
                    insertRoot(pcb, lo, 2);
                    assertEquals(DliStatus.OK, pcb.call("GU", buf, ssa(lo)));
                    assertEquals(3 * (n - (hi - lo) + 1), walk(pcb));
                    report("delete range, gap", n, t);
                    while (pcb.call("GU", buf, PART).ok()) {
                        assertEquals(DliStatus.OK, pcb.call("GHU", buf, PART));
                        assertEquals(DliStatus.OK, pcb.call("DLET", buf));
                    }
                }
            }
        }
    }
}
