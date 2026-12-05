// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import com.oliviadb.spring.OliviaDbAutoConfiguration;
import com.oliviadb.spring.OliviaDbProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/**
 * {@code oliviadb.randomizers}: an HDAM database whose DBD names a randomizing module (RMNAME=,
 * IMS Database Administration, "Determining which randomizing module to use (HDAM and PHDAM
 * only)") that is not registered is refused; {@code oliviadb.randomizers.[*]=OLVHASH1} chooses
 * OliviaDB's own module for every module; any other value stops the context.
 */
class RandomizersTest {
    static final String DBD = "         DBD   NAME=HDB,ACCESS=(HDAM,VSAM),RMNAME=(DFSHDC40,2,5)\n"
            + "         SEGM  NAME=ROOT,PARENT=0,BYTES=12\n"
            + "         FIELD NAME=(RK,SEQ,U),BYTES=4,START=1,TYPE=C\n";
    static final String PSB = "         PCB   TYPE=DB,DBDNAME=HDB,PROCOPT=A,KEYLEN=4\n"
            + "         SENSEG NAME=ROOT,PARENT=0\n"
            + "         PSBGEN LANG=COBOL,PSBNAME=HPSB\n";

    /** The properties as Spring binds them from {@code props}. */
    static OliviaDbProperties bind(Path dir, Map<String, String> props) throws Exception {
        Files.createDirectories(dir.resolve("lib"));
        Files.writeString(dir.resolve("lib/hdb.dbd"), DBD);
        Files.writeString(dir.resolve("lib/hpsb.psb"), PSB);
        var all = new java.util.HashMap<>(props);
        all.put("oliviadb.data-dir", dir.resolve("data").toString());
        all.put("oliviadb.library", dir.resolve("lib").toUri().toString());
        all.put("oliviadb.runtime", "ASCII_BE");
        return new Binder(new MapConfigurationPropertySource(all))
                .bind("oliviadb", OliviaDbProperties.class)
                .get();
    }

    static String insert(OliviaDbSystem sys) {
        try (DliProgram p = sys.schedule("HPSB", Runtime.ASCII_BE)) {
            return p.pcb(1)
                    .call("ISRT", "K001DATADATA".getBytes(StandardCharsets.ISO_8859_1), "ROOT     ")
                    .code();
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    @Test
    void withoutAnEntryTheModuleIsRefused(@TempDir Path dir) throws Exception {
        try (OliviaDbSystem sys = new OliviaDbAutoConfiguration().oliviaDbSystem(bind(dir, Map.of()))) {
            String got = insert(sys);
            String why = got.length() == 2 ? com.oliviadb.dli.jni.Jni.lastError() : got;
            assertTrue(!"  ".equals(got) && why.contains("DFSHDC40"), got + " / " + why);
        }
    }

    @Test
    void olvhash1UnderStar(@TempDir Path dir) throws Exception {
        OliviaDbProperties p = bind(dir, Map.of("oliviadb.randomizers.[*]", "OLVHASH1"));
        assertEquals(Map.of("*", "OLVHASH1"), p.getRandomizers());
        try (OliviaDbSystem sys = new OliviaDbAutoConfiguration().oliviaDbSystem(p)) {
            assertEquals("  ", insert(sys));
        }
    }

    @Test
    void anotherValueStopsTheContext(@TempDir Path dir) throws Exception {
        OliviaDbProperties p = bind(dir, Map.of("oliviadb.randomizers.DFSHDC40", "/opt/lib/librand.so"));
        IllegalStateException e =
                assertThrows(IllegalStateException.class, () -> new OliviaDbAutoConfiguration().oliviaDbSystem(p));
        assertTrue(e.getMessage().contains("oliviadb.randomizers.DFSHDC40"), e.getMessage());
    }
}
