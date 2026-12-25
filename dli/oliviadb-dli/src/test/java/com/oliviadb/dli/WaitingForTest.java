// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link DliException.LockWaitException#holders} and {@link DliProgram#waitingFor} (C ABI 23): the
 * host of two programs sees a deadlock that goes through a lock of its own, and resolves it.
 */
class WaitingForTest {
    private static final String DBD = """
                     DBD   NAME=CUSTDB,ACCESS=(HIDAM,VSAM)
                     SEGM  NAME=CUST,PARENT=0,BYTES=8
                     FIELD NAME=(CNO,SEQ,U),BYTES=4,START=1,TYPE=C
            """;
    private static final String PSB = """
                     PCB   TYPE=DB,DBDNAME=CUSTDB,PROCOPT=A,KEYLEN=4
                     SENSEG NAME=CUST,PARENT=0
                     PSBGEN LANG=COBOL,PSBNAME=CPSB
            """;
    private static final String ONE = "CUST    (CNO     = C001)";

    private static byte[] io() {
        return new byte[8];
    }

    @Test
    void aHostSeesACycleThroughALockOfItsOwn(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB);
            try (DliProgram p = sys.schedule("CPSB", Runtime.ASCII_BE)) {
                byte[] io = "C001AAAA".getBytes(StandardCharsets.ISO_8859_1);
                assertEquals(DliStatus.OK, p.pcb(1).call("ISRT", io, "CUST     "));
            }
            DliProgram a = sys.schedule("CPSB", Runtime.ASCII_BE).owner("A");
            DliProgram b = sys.schedule("CPSB", Runtime.ASCII_BE).owner("B").lockWait(0, 0);
            byte[] io = io();
            a.pcb(1).call("GHU", io, ONE);
            a.pcb(1).call("REPL", io);
            var e = assertThrows(
                    DliException.LockWaitException.class, () -> b.pcb(1).call("GHU", io(), ONE));
            assertEquals(List.of("A"), e.holders());
            assertEquals(List.of(), a.waitingFor());
            assertEquals(List.of("A"), b.waitingFor());
            b.abort();
            a.close();

            DliProgram c = sys.schedule("CPSB", Runtime.ASCII_BE);
            DliProgram d = sys.schedule("CPSB", Runtime.ASCII_BE).lockWait(0, 0);
            c.pcb(1).call("GU", io(), ONE);
            var shared = assertThrows(
                    DliException.LockWaitException.class, () -> d.pcb(1).call("GHU", io(), ONE));
            assertEquals(List.of(c), shared.holders(), "a program without an owner is itself");
            c.close();
            assertEquals(List.of(), d.waitingFor());
            d.close();
        }
    }
}
