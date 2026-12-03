// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.dli.jni.NativeLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The jar's copy of the JNI library: a JVM with neither {@code oliviadb.jni.lib} nor {@code
 * OLIVIADB_JNI_LIB} loads it from {@code /native/<os>-<arch>/} and makes a DL/I call. check.sh puts
 * the library it builds there and sets OLIVIADB_REQUIRE_NATIVE_JAR=1; without the copy the test
 * is skipped, said so, unless that is set.
 */
class BundledLibraryTest {
    /** The other JVM's program: prints where the library came from, the ABI version and a status. */
    public static void main(String[] args) throws IOException {
        int abi = com.oliviadb.dli.jni.Native.abiVersion();
        try (OliviaDbSystem sys = OliviaDbSystem.open(Path.of(args[0]))) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
            DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE);
            DliStatus st = p.pcb(1).call("GN", new byte[20]);
            p.abort();
            System.out.println(
                    NativeLoader.source() + " " + abi + " " + st.code().replace(' ', '_'));
        }
    }

    @Test
    void theJarsCopyIsLoaded(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        String res = "/native/" + NativeLoader.platform() + "/" + NativeLoader.fileName();
        boolean have = BundledLibraryTest.class.getResource(res) != null;
        if (!have) {
            assertTrue(
                    !"1".equals(System.getenv("OLIVIADB_REQUIRE_NATIVE_JAR")),
                    "OLIVIADB_REQUIRE_NATIVE_JAR=1 but the classes have no " + res);
            Assumptions.abort("SKIPPED: no " + res + " in the classes (check.sh puts it there)");
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(List.of(
                java,
                "-cp",
                System.getProperty("java.class.path"),
                BundledLibraryTest.class.getName(),
                dir.toString()));
        pb.environment().remove("OLIVIADB_JNI_LIB");
        // stdout only: the JVM may print notes on stderr (JAVA_TOOL_OPTIONS).
        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
        Process proc = pb.start();
        String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, proc.waitFor(), out);
        // GB: an unqualified GN reaches the end of the empty database (Messages and Codes, Volume 4,
        // IMS 15.5, "GB", page 156).
        assertEquals("jar " + com.oliviadb.dli.jni.Native.abiVersion() + " GB", out);
    }
}
