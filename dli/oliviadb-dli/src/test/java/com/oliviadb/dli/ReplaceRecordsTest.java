// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.dli.OliviaDbSystem.SegmentRecord;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A whole database set to a given content in one call ({@link OliviaDbSystem#replaceRecords}, {@link
 * OliviaDbSystem#checkRecords}, {@link OliviaDbSystem#exportRecords}; C ABI 20): validated first,
 * swapped atomically, read back in hierarchic sequence, and a program of the same store sees the new
 * content on its next call. The statuses are the DL/I rules of GU (blank: found; GE: segment not
 * found; Messages and Codes, Volume 4, "DL/I status codes").
 */
class ReplaceRecordsTest {
    static SegmentRecord cust(String key, String rest) {
        return new SegmentRecord("CUST", BasicScenarioTest.b((key + rest + " ".repeat(14)).substring(0, 20)));
    }

    static List<SegmentRecord> records(String... keys) {
        return java.util.Arrays.stream(keys).map(k -> cust(k, "NAME")).toList();
    }

    static void sameRecords(List<SegmentRecord> want, List<SegmentRecord> got) {
        assertEquals(want.size(), got.size());
        for (int i = 0; i < want.size(); i++) {
            assertEquals(want.get(i).segment(), got.get(i).segment());
            assertArrayEquals(want.get(i).image(), got.get(i).image());
        }
    }

    @Test
    void replaceCheckAndExport(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
            List<SegmentRecord> first = records("C00001", "C00002");
            // Validation writes nothing.
            assertEquals(2, sys.checkRecords("BANKDB", first, Runtime.ASCII_BE));
            assertEquals(0, sys.exportRecords("BANKDB").size());
            assertEquals(2, sys.replaceRecords("BANKDB", first, Runtime.ASCII_BE));
            sameRecords(first, sys.exportRecords("BANKDB"));
            // A program of the store sees the new content: GU of a key that is there, of one that is not.
            try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                assertEquals("  ", CallGroupTest.gu(p.pcb(1), "C00002"));
                assertEquals("GE", CallGroupTest.gu(p.pcb(1), "C00003"));
            }
            // A replacement drops what is not in it.
            List<SegmentRecord> second = records("C00003");
            assertEquals(1, sys.replaceRecords("BANKDB", second, Runtime.ASCII_BE));
            sameRecords(second, sys.exportRecords("BANKDB"));
            // Replacing a database with its own export leaves it as it is.
            assertEquals(1, sys.replaceRecords("BANKDB", sys.exportRecords("BANKDB"), Runtime.ASCII_BE));
            sameRecords(second, sys.exportRecords("BANKDB"));
        }
    }

    @Test
    void aBadInputLeavesTheOldContent(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD);
            List<SegmentRecord> old = records("C00001");
            sys.replaceRecords("BANKDB", old, Runtime.ASCII_BE);
            // The same key twice, and a segment the database does not have.
            IllegalStateException e = assertThrows(
                    IllegalStateException.class,
                    () -> sys.replaceRecords("BANKDB", records("C00009", "C00009"), Runtime.ASCII_BE));
            assertTrue(e.getMessage().contains("BANKDB"), e.getMessage());
            assertThrows(
                    IllegalStateException.class,
                    () -> sys.checkRecords(
                            "BANKDB", List.of(new SegmentRecord("NOSUCH", new byte[4])), Runtime.ASCII_BE));
            assertThrows(IllegalStateException.class, () -> sys.exportRecords("NOSUCHDB"));
            sameRecords(old, sys.exportRecords("BANKDB"));
            assertThrows(
                    NullPointerException.class,
                    () -> sys.replaceRecords(
                            "BANKDB", java.util.Arrays.asList((SegmentRecord) null), Runtime.ASCII_BE));
        }
    }

    @Test
    void exportToAFileAndImportBack(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir.resolve("store"))) {
            sys.define(BasicScenarioTest.DBD);
            List<SegmentRecord> rows = records("C00001", "C00002");
            sys.replaceRecords("BANKDB", rows, Runtime.ASCII_BE);
            Path file = dir.resolve("bankdb.unload");
            assertEquals(2, sys.exportDatabase("BANKDB", file));
            assertTrue(java.nio.file.Files.size(file) > 0);
            // Into a second, empty store with the same DBD.
            try (OliviaDbSystem other = OliviaDbSystem.open(dir.resolve("other"))) {
                other.define(BasicScenarioTest.DBD);
                assertEquals(2, other.importDatabase("BANKDB", file, Runtime.ASCII_BE));
                sameRecords(rows, other.exportRecords("BANKDB"));
            }
            // Into a database emptied by a replacement: refused, and it says why (it used to answer
            // the count and show nothing).
            sys.replaceRecords("BANKDB", List.of(), Runtime.ASCII_BE);
            IllegalStateException e = assertThrows(
                    IllegalStateException.class, () -> sys.importDatabase("BANKDB", file, Runtime.ASCII_BE));
            assertTrue(e.getMessage().contains("tombstones"), e.getMessage());
            assertEquals(0, sys.exportRecords("BANKDB").size());
            assertThrows(IllegalStateException.class, () -> sys.exportDatabase("NOSUCHDB", file));
            assertThrows(
                    IllegalStateException.class,
                    () -> sys.importDatabase("BANKDB", dir.resolve("absent"), Runtime.ASCII_BE));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void hdUnloadNeedsTheExtension(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD);
            IllegalStateException e = assertThrows(
                    IllegalStateException.class,
                    () -> sys.loadHdUnload("BANKDB", new byte[] {0, 4, 0, 0}, Runtime.ASCII_BE));
            assertTrue(e.getMessage().contains("oliviadb_load_hd_unload"), e.getMessage());
            assertThrows(NullPointerException.class, () -> sys.loadHdUnload("BANKDB", null, Runtime.ASCII_BE));
        }
    }

    @Test
    void importAndExportAreNotInClientMode() {
        try (OliviaDbSystem sys = CallGroupTest.connect()) {
            IllegalStateException e =
                    assertThrows(IllegalStateException.class, () -> sys.exportDatabase("BANKDB", Path.of("x.unload")));
            assertTrue(e.getMessage().contains("client mode"), e.getMessage());
        }
    }

    @Test
    void notInClientMode() {
        try (OliviaDbSystem sys = CallGroupTest.connect()) {
            IllegalStateException e = assertThrows(
                    IllegalStateException.class,
                    () -> sys.replaceRecords("BANKDB", records("C00001"), Runtime.ASCII_BE));
            assertTrue(e.getMessage().contains("client mode"), e.getMessage());
        }
    }
}
