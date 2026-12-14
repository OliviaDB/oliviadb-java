// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Independent reads through distinct database PCBs in one request ({@link Pcb#callReads}, C ABI
 * 19; spec {@code dli-programs.md} 3.8). Each member keeps its own PCB position. The expected
 * statuses are DL/I's own: GU of a key that does not exist is GE, GN past the last root is GB (IBM,
 * IMS Application Programming API Reference, status codes).
 */
class CallReadsTest {
    static final String PSB2 = BasicScenarioTest.fixture("read2psb.psb");

    static byte[][] area(String ssa) {
        return new byte[][] {new byte[20], BasicScenarioTest.b(ssa)};
    }

    @Test
    void sizesAndModeAreChecked(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD).define(PSB2);
            try (DliProgram p = sys.schedule("READ2PSB", Runtime.ASCII_BE)) {
                Pcb a = p.pcb(1);
                Pcb b = p.pcb(2);
                byte[][][] args = {area("CUST     "), area("CUST     ")};
                int[] st = new int[2];
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Pcb.callReads(new Pcb[] {a}, new String[] {"GU"}, new byte[][][] {args[0]}, new int[1]));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Pcb.callReads(new Pcb[] {a, a}, new String[] {"GN", "GN"}, args, st));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> Pcb.callReads(new Pcb[] {a, b}, new String[] {"GN"}, args, st));
                // In process there is no server: refused, nothing sent.
                IllegalStateException e = assertThrows(
                        IllegalStateException.class,
                        () -> Pcb.callReads(new Pcb[] {a, b}, new String[] {"GN", "GN"}, args, st));
                assertTrue(e.getMessage().contains("DL/I server"), e.getMessage());
            }
        }
    }

    @Test
    void twoReadsInOneRequest() {
        try (OliviaDbSystem sys = CallGroupTest.connect()) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA).define(PSB2);
            try (DliProgram w = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                Pcb pcb = w.pcb(1);
                byte[][][] rows = {
                    {BasicScenarioTest.b("R00001ONE           "), CallGroupTest.CUST},
                    {BasicScenarioTest.b("R00002TWO           "), CallGroupTest.CUST}
                };
                int[] st = new int[2];
                byte[][] masks = {new byte[pcb.mask().length], new byte[pcb.mask().length]};
                assertEquals(2, pcb.callGroupSync(new String[] {"ISRT", "ISRT"}, rows, st, masks, new int[1]));
                assertEquals(0, st[0] | st[1]);
            }
            try (DliProgram p = sys.schedule("READ2PSB", Runtime.ASCII_BE)) {
                Pcb a = p.pcb(1);
                Pcb b = p.pcb(2);
                byte[][][] args = {area("CUST    (CUSTNO  = R00001)"), area("CUST    (CUSTNO  = R00002)")};
                int[] st = new int[2];
                assertEquals(2, Pcb.callReads(new Pcb[] {a, b}, new String[] {"GU", "GU"}, args, st));
                assertEquals(0, st[0]);
                assertEquals(0, st[1]);
                assertArrayEquals(BasicScenarioTest.b("R00001ONE           "), args[0][0]);
                assertArrayEquals(BasicScenarioTest.b("R00002TWO           "), args[1][0]);
                // Each PCB holds its own position: the PCB masks carry the segment name and status.
                assertEquals("CUST", a.segmentName().trim());
                assertEquals("CUST", b.segmentName().trim());
                // A member that fails does not hide the answer of the other one (GE for a missing key).
                byte[][][] mixed = {area("CUST    (CUSTNO  = Z99999)"), area("CUST    (CUSTNO  = R00001)")};
                assertEquals(2, Pcb.callReads(new Pcb[] {a, b}, new String[] {"GU", "GU"}, mixed, st));
                assertEquals(('G' << 8) | 'E', st[0]);
                assertEquals(0, st[1]);
                assertArrayEquals(BasicScenarioTest.b("R00001ONE           "), mixed[1][0]);
            }
        }
    }
}
