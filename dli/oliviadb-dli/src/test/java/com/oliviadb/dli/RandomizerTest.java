// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * HDAM databases and their randomizing module (C ABI 15, {@code oliviadb_register_olvhash1}). IMS
 * places the roots of an HDAM database with the module its DBD names in RMNAME= (IMS Database
 * Administration, "Determining which randomizing module to use (HDAM and PHDAM only)"); the
 * native library includes no vendor module, so a database whose module is not registered is
 * refused, naming it, and {@link OliviaDbSystem#registerOlvhash1} is the explicit choice of
 * OliviaDB's own module instead.
 */
class RandomizerTest {
    static final String DBD = "         DBD   NAME=HDB,ACCESS=(HDAM,VSAM),RMNAME=(DFSHDC40,2,5)\n"
            + "         SEGM  NAME=ROOT,PARENT=0,BYTES=12\n"
            + "         FIELD NAME=(RK,SEQ,U),BYTES=4,START=1,TYPE=C\n";
    static final String PSB = "         PCB   TYPE=DB,DBDNAME=HDB,PROCOPT=A,KEYLEN=4\n"
            + "         SENSEG NAME=ROOT,PARENT=0\n"
            + "         PSBGEN LANG=COBOL,PSBNAME=HPSB\n";

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** ISRT of a root: its status, or the reason the program could not be scheduled. */
    static String insert(OliviaDbSystem sys, String key) {
        try (DliProgram p = sys.schedule("HPSB", Runtime.ASCII_BE)) {
            DliStatus st = p.pcb(1).call("ISRT", b(key + "DATADATA"), "ROOT     ");
            return st.code();
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    @Test
    void anUnregisteredModuleIsRefusedNamingIt(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB);
            String got = insert(sys, "K001");
            assertTrue(!"  ".equals(got), "the root is not placed with another module: " + got);
            String why = got.length() == 2 ? com.oliviadb.dli.jni.Jni.lastError() : got;
            assertTrue(why.contains("DFSHDC40"), why);
        }
    }

    @Test
    void olvhash1UnderStarServesEveryModule(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB).registerOlvhash1("*");
            assertEquals("  ", insert(sys, "K001"));
            try (DliProgram p = sys.schedule("HPSB", Runtime.ASCII_BE)) {
                byte[] io = new byte[12];
                assertEquals(
                        "  ",
                        p.pcb(1).call("GU  ", io, "ROOT    (RK      = K001)").code());
                assertEquals("K001DATADATA", new String(io, StandardCharsets.ISO_8859_1));
            }
        }
    }

    @Test
    void olvhash1UnderTheModuleName(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(DBD).define(PSB).registerOlvhash1("DFSHDC40");
            assertEquals("  ", insert(sys, "K002"));
        }
    }

    @Test
    void aNullModuleNameIsRefused(@TempDir Path dir) {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            assertThrows(IllegalStateException.class, () -> sys.registerOlvhash1(null));
        }
    }
}
