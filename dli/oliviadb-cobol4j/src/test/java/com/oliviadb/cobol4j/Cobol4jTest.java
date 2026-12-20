// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.cobol4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.OliviaDbSystem.SegmentRecord;
import com.oliviadb.dli.Runtime;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A COBOL program compiled by opensource COBOL 4J (v2.1.0-hotfix1) runs its {@code CALL 'CBLTDLI'}
 * statements on an OliviaDB store through {@link CBLTDLI}, found through {@code COB_PACKAGE_PATH}.
 * The expected output is derived from the DL/I rules of GU, GN, ISRT and REPL (IMS Application
 * Programming, "DL/I calls"): status blank when found, GE for a segment that is not there, GB at the
 * end of the database, twins in key order; it is not taken from a run.
 *
 * <p>Needs the compiler: the environment variable {@code COBJ} names {@code cobj} (built from the release
 * source of opensource COBOL 4J, with {@code COB_CONFIG_DIR} and {@code COB_COPY_DIR} as its install
 * sets them) and the system property {@code libcobj.jar} the release's {@code libcobj.jar}. Without
 * {@code COBJ} the test is skipped, unless OLIVIADB_REQUIRE_CLIENTS=1.
 */
class Cobol4jTest {
    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    static String fixture(String name) throws IOException {
        return Files.readString(Path.of("../../tools/dli", name));
    }

    static String run(Path dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd)
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        assertEquals(true, p.waitFor(120, TimeUnit.SECONDS), "timeout: " + String.join(" ", cmd));
        assertEquals(0, p.exitValue(), String.join(" ", cmd) + "\n" + out);
        return out;
    }

    @Test
    void aCompiledProgramCallsCbltdliOnOliviaDb(@TempDir Path dir) throws Exception {
        String cobj = System.getenv("COBJ");
        if (cobj == null || cobj.isEmpty()) {
            Assumptions.assumeFalse(
                    "1".equals(System.getenv("OLIVIADB_REQUIRE_CLIENTS")), "OLIVIADB_REQUIRE_CLIENTS=1 and no COBJ");
            Assumptions.abort("SKIPPED: COBJ (the opensource COBOL 4J compiler) is not set");
        }
        String libcobj = System.getProperty("libcobj.jar");
        assertNotNull(libcobj);
        Path store = dir.resolve("store");
        try (OliviaDbSystem sys = OliviaDbSystem.open(store)) {
            sys.define(fixture("bankdb.dbd")).define(fixture("readpsb.psb"));
            sys.replaceRecords(
                    "BANKDB",
                    List.of(
                            new SegmentRecord("CUST", b("C00001ALPHA     " + "    ")),
                            new SegmentRecord("CUST", b("C00002BRAVO     " + "    ")),
                            new SegmentRecord("CUST", b("C00003CHARLIE   " + "    "))),
                    Runtime.ASCII_BE);
        }
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        run(
                dir,
                cobj,
                "-B",
                "-cp " + libcobj,
                "-o",
                classes.toString(),
                Path.of("src/test/cobol/DLIDEMO.cbl").toAbsolutePath().toString());

        Path ownClasses = Path.of(CBLTDLI.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        Path dliClasses = Path.of(OliviaDbSystem.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        String cp = String.join(
                java.io.File.pathSeparator, libcobj, dliClasses.toString(), ownClasses.toString(), classes.toString());
        ProcessBuilder pb = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Doliviadb.jni.lib=" + System.getProperty("oliviadb.jni.lib"),
                        "--enable-native-access=ALL-UNNAMED",
                        "-cp",
                        cp,
                        "com.oliviadb.cobol4j.Runner",
                        store.toString(),
                        Path.of("../../tools/dli").toAbsolutePath().normalize().toString(),
                        "READPSB",
                        "DLIDEMO")
                .directory(dir.toFile())
                .redirectErrorStream(true);
        pb.environment().put("COB_PACKAGE_PATH", "com.oliviadb.cobol4j");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        assertEquals(true, p.waitFor(120, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), out);

        assertEquals(
                String.join(
                                "\n",
                                "GU C00002 STATUS=[  ] BRAVO     ",
                                "GU C00009 STATUS=[GE]",
                                "ISRT C00009 STATUS=[  ]",
                                "REPL C00002 STATUS=[  ]",
                                "GN C00001 ALPHA     ",
                                "GN C00002 BRAVO-NEW ",
                                "GN C00003 CHARLIE   ",
                                "GN C00009 NINE      ",
                                "END STATUS=[GB]")
                        + "\n",
                out.lines()
                        .filter(l -> l.matches("^(GU|GN|ISRT|REPL|END) .*"))
                        .collect(java.util.stream.Collectors.joining("\n", "", "\n")));

        // What the program did is in the database: C00009 inserted, C00002 replaced.
        try (OliviaDbSystem sys = OliviaDbSystem.open(store)) {
            sys.define(fixture("bankdb.dbd"));
            List<SegmentRecord> rows = sys.exportRecords("BANKDB");
            assertEquals(4, rows.size());
            assertEquals(
                    "C00002BRAVO-NEW",
                    new String(rows.get(1).image(), StandardCharsets.ISO_8859_1)
                            .substring(0, 16)
                            .trim());
            assertEquals(
                    "C00009NINE",
                    new String(rows.get(3).image(), StandardCharsets.ISO_8859_1)
                            .substring(0, 16)
                            .trim());
        }
    }
}
