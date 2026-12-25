// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.maven;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The goal {@code oliviadb:schema}: emits the schema, plans it, and deploys only on the explicit opt-in. */
class SchemaMojoTest {
    static final String CLI = System.getenv("OLIVIADB_CLI");

    static void needCli() {
        if (CLI == null) {
            assertNotEquals(
                    "1", System.getenv("OLIVIADB_REQUIRE_CLI"), "OLIVIADB_CLI is required (OLIVIADB_REQUIRE_CLI=1)");
            assumeTrue(false, "OLIVIADB_CLI not set");
        }
    }

    static SchemaMojo mojo(Path dir, int version) {
        SchemaMojo m = new SchemaMojo();
        m.schemaName = "sample";
        m.schemaVersion = version;
        m.classes = List.of("com.oliviadb.maven.Sample");
        m.classpath = List.of();
        m.outputFile = dir.resolve("out/sample.olv").toFile();
        m.oliviadb = CLI;
        return m;
    }

    @Test
    void writesTheOlv(@TempDir Path dir) throws Exception {
        mojo(dir, 1).execute();
        assertEquals(
                "schema sample version 1\n\naggregate Sample {\n  key id: string(12)\n  1 name: string(40)\n}\n",
                Files.readString(dir.resolve("out/sample.olv")));
    }

    @Test
    void defaultOutputIsNamedAfterTheConfiguredSchema(@TempDir Path dir) throws Exception {
        // schemaName set in the POM (not as a -D property): the default file name must still be it.
        SchemaMojo m = mojo(dir, 1);
        m.outputFile = null;
        m.buildDirectory = dir.resolve("target").toFile();
        m.execute();
        assertTrue(Files.isRegularFile(dir.resolve("target/oliviadb/sample.olv")));
    }

    @Test
    void anUncompiledProjectSaysToCompileFirst(@TempDir Path dir) {
        // OliviaDB/oliviadb#290: `mvn oliviadb:schema` on a project that was not compiled used to
        // end in a bare ClassNotFoundException.
        SchemaMojo m = mojo(dir, 1);
        m.classes = List.of("com.example.NotCompiledYet");
        org.apache.maven.plugin.MojoExecutionException e =
                assertThrows(org.apache.maven.plugin.MojoExecutionException.class, m::execute);
        assertTrue(
                e.getMessage().contains("com.example.NotCompiledYet")
                        && e.getMessage().contains("mvn compile oliviadb:schema"),
                e.getMessage());
    }

    @Test
    void failsOnABreakingPlan(@TempDir Path dir) throws Exception {
        needCli();
        Path deployed = dir.resolve("deployed.olv");
        Files.writeString(
                deployed,
                "schema sample version 1\n\naggregate Sample {\n  key id: string(20)\n  1 name: string(40)\n}\n");
        SchemaMojo m = mojo(dir, 2);
        m.deployed = deployed.toFile();
        MojoFailureException ex = assertThrows(MojoFailureException.class, m::execute);
        assertTrue(ex.getMessage().contains("REFUSED"), ex.getMessage());
        m.schemaVersion = 2;
        Files.writeString(
                deployed,
                "schema sample version 1\n\naggregate Sample {\n  key id: string(12)\n  1 name: string(40)\n}\n");
        m.execute();
    }

    @Test
    void devDeployNeedsTheOptIn(@TempDir Path dir) throws Exception {
        needCli();
        File target = dir.resolve("dev.olv").toFile();
        SchemaMojo m = mojo(dir, 1);
        m.devDeployTarget = target;
        m.execute();
        assertFalse(target.exists(), "off by default: nothing deployed");
        m.devAutoDeploy = true;
        m.execute();
        assertTrue(target.exists());
        // An incompatible change (the key part's type) is refused and the file is left as it was.
        String before = Files.readString(target.toPath());
        Files.writeString(target.toPath(), before.replace("string(12)", "string(20)"));
        SchemaMojo again = mojo(dir, 2);
        again.devDeployTarget = target;
        again.devAutoDeploy = true;
        assertThrows(MojoFailureException.class, again::execute);
        assertTrue(Files.readString(target.toPath()).contains("string(20)"));
    }
}
