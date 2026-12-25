// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** GSAM data sets loaded, named and read through the binding; a program ended by a call. */
class DataSetTest {
    static final String DBD =
            "         DBD   NAME=GS,ACCESS=(GSAM,BSAM)\n         DATASET DD1=GIN,DD2=GOUT,RECFM=F,RECORD=20\n";
    static final String PSB = "         PCB   TYPE=GSAM,DBDNAME=GS,PROCOPT=GS\n"
            + "         PCB   TYPE=GSAM,DBDNAME=GS,PROCOPT=LS\n         PSBGEN LANG=COBOL,PSBNAME=COPY,CMPAT=YES\n";

    static List<byte[]> records(int n) {
        List<byte[]> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(String.format("REC%02d%15s", i, "").getBytes(StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    @Test
    void aProgramCopiesTheNamedDataSets(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB).setDd("GIN", "PROD.IN").setDd("GOUT", "PROD.OUT");
            sys.writeDataset("PROD.IN", records(3));
            try (DliProgram p = sys.schedule("COPY", Runtime.ASCII_BE)) {
                byte[] io = new byte[20];
                while (p.pcb(1).call("GN", io).ok()) {
                    assertTrue(p.pcb(2).call("ISRT", io).ok());
                }
            }
            List<byte[]> out = sys.readDataset("PROD.OUT");
            assertEquals(3, out.size());
            for (int i = 0; i < 3; i++) {
                assertArrayEquals(records(3).get(i), out.get(i));
            }
            assertEquals(List.of(), sys.readDataset("PROD.NONE"));
            // A dummy input: the end of the data set at once.
            sys.setDd("GIN", null);
            try (DliProgram p = sys.schedule("COPY", Runtime.ASCII_BE)) {
                assertEquals("GB", p.pcb(1).call("GN", new byte[20]).code());
            }
        }
    }

    @Test
    void aProgramEndedByACallHasEnded(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB);
            try (DliProgram p = sys.schedule("COPY", Runtime.ASCII_BE)) {
                assertFalse(p.isEnded());
                DliException.DliAbendException e = assertThrows(
                        DliException.DliAbendException.class, () -> p.ioPcb().callArgs("ROLL"));
                assertEquals("U0778", e.abend());
                assertTrue(p.isEnded());
            }
        }
    }
}
