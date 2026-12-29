// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    static final String DBD = fixture("bankdb.dbd");
    static final String PSBL = fixture("loadpsb.psb");
    static final String PSBA = fixture("readpsb.psb");

    /** The definitions, also the DL/I library the test server serves (tools/test-server.sh). */
    static String fixture(String name) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of("../../tools/dli", name));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void basicScenario(@TempDir java.nio.file.Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            scenario(sys);
        }
    }

    /**
     * Client mode (C ABI 14): the same scenario through a DL/I server (the test server's dli section
     * serves tools/dli to principal sdk-agent; tools/test-server.sh exports OLIVIADB_DLI_TEST_SERVER). A
     * different source of BANKDB is refused, as is a local engine function.
     */
    @Test
    void basicScenarioThroughAServer() {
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
        try (OliviaDbSystem sys = OliviaDbSystem.connect(addr, o)) {
            assertTrue(sys.isRemote());
            scenario(sys);
            // A commit point that changed data, asked about by its program, also once ended.
            DliProgram p = sys.schedule("LOADPSB", Runtime.ASCII_BE);
            assertEquals(DliStatus.OK, p.pcb(1).call("ISRT", b("C00009OUTCOME   XXXX"), "CUST     "));
            p.close();
            assertTrue(p.outcome());
            IllegalStateException e =
                    assertThrows(IllegalStateException.class, () -> sys.define(DBD.replace("BYTES=20", "BYTES=24")));
            assertTrue(e.getMessage().contains("BANKDB"), e.getMessage());
            e = assertThrows(
                    IllegalStateException.class, () -> sys.mapDatabase("BANKDB", java.nio.file.Path.of("/tmp/x")));
            assertTrue(e.getMessage().contains("client mode"), e.getMessage());
        }
    }

    static void scenario(OliviaDbSystem sys) {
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
                DliException.class, () -> pcb.getUnique(SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.EQ, "C00009")));
        // NE is Table 38's alphabetic operator: the first customer that is not C00001.
        SsaList ne = SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.NE, "C00001");
        assertArrayEquals(b("CUST    (CUSTNO  NEC00001)"), ne.bytes(Runtime.ASCII_BE)[0]);
        Path path = pcb.getUnique(ne);
        assertArrayEquals(b("C00002"), path.bytes(0, 6));
        p.abort();
    }
}
