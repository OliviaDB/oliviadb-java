// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The scenario of the core's C ABI test {@code tests/c/basic.c} through this API, with the same
 * statuses and bytes: load a HIDAM database, LC for a root out of sequence (Messages and Codes,
 * Volume 4, "LC"), GU with a qualified SSA and its key feedback, GNP, a packed field compared byte
 * by byte (System Utilities, "FIELD statement", TYPE=), GN, GE and AC.
 */
class BasicScenarioTest {
    static final String DBD = """
                     DBD   NAME=BANKDB,ACCESS=(HIDAM,VSAM)
                     SEGM  NAME=CUST,PARENT=0,BYTES=20
                     FIELD NAME=(CUSTNO,SEQ,U),BYTES=6,START=1,TYPE=C
                     FIELD NAME=CNAME,BYTES=10,START=7,TYPE=C
                     SEGM  NAME=ACCT,PARENT=CUST,BYTES=12
                     FIELD NAME=(ACCTNO,SEQ,U),BYTES=4,START=1,TYPE=C
                     FIELD NAME=BAL,BYTES=4,START=5,TYPE=P
                     DBDGEN
                     FINISH
                     END
            """;
    static final String PSBL = """
                     PCB   TYPE=DB,DBDNAME=BANKDB,PROCOPT=L,KEYLEN=10
                     SENSEG NAME=CUST,PARENT=0
                     SENSEG NAME=ACCT,PARENT=CUST
                     PSBGEN LANG=COBOL,PSBNAME=LOADPSB,CMPAT=YES
                     END
            """;
    static final String PSBA = """
            DBPCB    PCB   TYPE=DB,DBDNAME=BANKDB,PROCOPT=A,KEYLEN=10
                     SENSEG NAME=CUST,PARENT=0
                     SENSEG NAME=ACCT,PARENT=CUST
                     PSBGEN LANG=COBOL,PSBNAME=READPSB,CMPAT=YES
                     END
            """;

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void basicScenario(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSBL).define(PSBA);
            try (DliProgram p = sys.schedule("LOADPSB", Runtime.ASCII_BE)) {
                assertEquals(1, p.pcbCount(), "database PCBs (the I/O PCB is ioPcb())");
                Pcb pcb = p.pcb(1);
                assertEquals("BANKDB", pcb.dbdName(), "PCB DBD name at program start");
                for (String c : new String[] {"C00001ALPHA     XXXX", "C00002BRAVO     XXXX", "C00003CHARLIE   XXXX"}) {
                    assertEquals(DliStatus.OK, pcb.call("ISRT", b(c), "CUST     "), "load customer");
                    for (int a = 0; a < 2; a++) {
                        byte[] seg = {'A', '0', '0', (byte) ('1' + a), 0x00, 0x01, 0x23, 0x4C, ' ', ' ', ' ', ' '};
                        assertEquals(DliStatus.OK, pcb.call("ISRT", seg, "ACCT     "), "load account");
                    }
                }
                assertEquals(
                        "LC",
                        pcb.call("ISRT", b("C00002BRAVO     XXXX"), "CUST     ").code());
            }
            DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE);
            Pcb pcb = p.pcb(1);
            byte[] io = new byte[64];
            Arrays.fill(io, (byte) ' ');
            SsaList q = SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.EQ, "C00002");
            assertArrayEquals(b("CUST    (CUSTNO  = C00002)"), q.bytes(Runtime.ASCII_BE)[0]);
            assertEquals(DliStatus.OK, pcb.call("GU", io, q.bytes(Runtime.ASCII_BE)));
            assertArrayEquals(b("C00002BRAVO"), Arrays.copyOf(io, 11));
            assertArrayEquals(b("C00002"), Arrays.copyOf(pcb.keyFeedback(), 6), "key feedback");
            assertEquals("01", pcb.level());
            assertEquals("CUST", pcb.segmentName());

            assertEquals(DliStatus.OK, pcb.call("GNP", io));
            assertArrayEquals(b("A001"), Arrays.copyOf(io, 4));
            assertEquals("C00002A001", pcb.keyFeedbackText());
            assertEquals(10, pcb.keyFeedbackLength());
            assertEquals(10, pcb.mask()[31], "key feedback length, a big-endian fullword");

            // A packed field is compared byte by byte: +1234 with sign F does not equal the
            // stored +1234 with sign C; with sign C it does.
            byte[][] f = SsaList.of("CUST")
                    .qualify("CUSTNO", SsaList.Op.EQ, "C00003")
                    .ssa("ACCT")
                    .qualify("BAL", SsaList.Op.EQ, new byte[] {0x00, 0x01, 0x23, 0x4F})
                    .bytes(Runtime.ASCII_BE);
            assertEquals("GE", pcb.call("GU", io, f).code());
            byte[][] c = SsaList.of("CUST")
                    .qualify("CUSTNO", SsaList.Op.EQ, "C00003")
                    .ssa("ACCT")
                    .qualify("BAL", SsaList.Op.EQ, new byte[] {0x00, 0x01, 0x23, 0x4C})
                    .bytes(Runtime.ASCII_BE);
            assertEquals(DliStatus.OK, pcb.call("GU", io, c));
            assertEquals("C00003A001", pcb.keyFeedbackText());

            assertEquals(DliStatus.OK, pcb.call("GN", io));
            assertArrayEquals(b("A002"), Arrays.copyOf(io, 4));

            assertEquals("GE", pcb.call("GU", io, "CUST    (CUSTNO  = C00009)").code());
            assertEquals("AC", pcb.call("GU", io, "NOSUCH   ").code());
            assertEquals("AC", pcb.status().code(), "status in the PCB");
            // The typed form throws for a status.
            assertThrows(
                    DliException.class,
                    () -> pcb.getUnique(SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.EQ, "C00009")));
            // NE is Table 38's alphabetic operator: the first customer that is not C00001.
            SsaList ne = SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.NE, "C00001");
            assertArrayEquals(b("CUST    (CUSTNO  NEC00001)"), ne.bytes(Runtime.ASCII_BE)[0]);
            Path path = pcb.getUnique(ne);
            assertArrayEquals(b("C00002"), path.bytes(0, 6));
            p.abort();
        }
    }
}
