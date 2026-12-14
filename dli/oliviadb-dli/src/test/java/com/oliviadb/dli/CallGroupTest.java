// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Ordered call groups on a PCB ({@link Pcb#callGroup}, C ABI 17) and a group closed by a commit
 * point ({@link Pcb#callGroupSync}, C ABI 18; spec {@code dli-programs.md} 3.7): the group's
 * members run in order up to the first nonblank status, and with a commit point a group whose
 * members all returned blank is durable before the answer, while a group a member stopped
 * commits nothing. The expected statuses are DL/I's own: ISRT of a key that exists is II, GU of
 * a key that does not is GE (IBM, IMS Application Programming API Reference, status codes).
 */
class CallGroupTest {
    static final byte[] CUST = "CUST     ".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

    static byte[][] area(String record) {
        return new byte[][] {BasicScenarioTest.b(record), CUST};
    }

    static String gu(Pcb pcb, String key) {
        byte[] io = new byte[20];
        DliStatus st = pcb.call("GU", io, "CUST    (CUSTNO  = " + key + ")");
        return st == DliStatus.OK ? "  " : st.code();
    }

    static OliviaDbSystem connect() {
        String addr = System.getenv("OLIVIADB_DLI_TEST_SERVER");
        if (addr == null || addr.isEmpty()) {
            if ("1".equals(System.getenv("OLIVIADB_REQUIRE_DLI"))) {
                throw new AssertionError("OLIVIADB_REQUIRE_DLI=1 but OLIVIADB_DLI_TEST_SERVER is not set");
            }
            org.junit.jupiter.api.Assumptions.abort("SKIPPED: OLIVIADB_DLI_TEST_SERVER is not set (a DL/I server)");
        }
        ConnectOptions o =
                new ConnectOptions().key(System.getenv("OLIVIADB_API_KEY")).serverName("localhost");
        if (System.getenv("OLIVIADB_CA_FILE") != null) {
            o.caFile(System.getenv("OLIVIADB_CA_FILE"));
        }
        return OliviaDbSystem.connect(addr, o);
    }

    @Test
    void sizesAndModeAreChecked(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
            try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                Pcb pcb = p.pcb(1);
                byte[][][] args = {{BasicScenarioTest.b("L00001ONE           "), CUST}};
                int[] st = new int[1];
                byte[][] masks = {new byte[pcb.mask().length]};
                assertThrows(
                        IllegalArgumentException.class,
                        () -> pcb.callGroupSync(new String[] {"ISRT"}, args, st, masks, new int[2]));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> pcb.callGroupSync(new String[] {"ISRT", "ISRT"}, args, st, masks, new int[1]));
                // In process there is no server: refused, nothing sent.
                IllegalStateException e = assertThrows(
                        IllegalStateException.class,
                        () -> pcb.callGroupSync(new String[] {"ISRT"}, args, st, masks, new int[1]));
                assertTrue(e.getMessage().contains("DL/I server"), e.getMessage());
            }
        }
    }

    @Test
    void aGroupClosedByACommitPoint() {
        try (OliviaDbSystem sys = connect()) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
            try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                Pcb pcb = p.pcb(1);
                // Every member blank: committed, so a backout afterwards keeps both segments.
                byte[][][] ok = {area("G00001ONE           "), area("G00002TWO           ")};
                int[] st = new int[2];
                int[] done = new int[1];
                byte[][] masks = {new byte[pcb.mask().length], new byte[pcb.mask().length]};
                assertEquals(2, pcb.callGroupSync(new String[] {"ISRT", "ISRT"}, ok, st, masks, done));
                assertEquals(0, st[0]);
                assertEquals(0, st[1]);
                assertEquals(1, done[0], "the commit point was made");
                p.backout();
                assertEquals("  ", gu(pcb, "G00001"));
                assertEquals("  ", gu(pcb, "G00002"));

                // The second member is a duplicate key (II): the group stops there, nothing is
                // committed, and a backout takes the first member's insert away too.
                byte[][][] stopped = {area("G00003THREE         "), area("G00001AGAIN         ")};
                assertEquals(2, pcb.callGroupSync(new String[] {"ISRT", "ISRT"}, stopped, st, masks, done));
                assertEquals(0, st[0]);
                assertEquals(('I' << 8) | 'I', st[1], "II: the key exists");
                assertEquals(0, done[0], "a stopped group commits nothing");
                p.backout();
                assertEquals("GE", gu(pcb, "G00003"));
                assertEquals("  ", gu(pcb, "G00001"));
            }
        }
    }
}
