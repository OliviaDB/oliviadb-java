// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.codegen.maven;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;

class DbdMojoTest {
    private static DbdMojo mojo(Path dir, String exe) {
        DbdMojo m = new DbdMojo();
        m.executable = exe;
        m.dbd = List.of(dir.resolve("dbd").toFile());
        m.psb = List.of(dir.resolve("psb").toFile());
        m.copybooks = List.of(dir.resolve("cpy").toFile());
        m.target = "plain";
        m.packageName = "com.example.auth";
        m.outputDirectory = dir.resolve("gen").toFile();
        m.mappingFile = dir.resolve("mapping.json").toFile();
        m.project = new MavenProject();
        return m;
    }

    @Test
    void theCommandLineNamesEveryInput(@org.junit.jupiter.api.io.TempDir Path dir) {
        DbdMojo m = mojo(dir, "oliviadb");
        assertEquals(
                List.of(
                        "oliviadb",
                        "codegen",
                        "java",
                        "--dbd",
                        dir.resolve("dbd").toString(),
                        "--psb",
                        dir.resolve("psb").toString(),
                        "--copybooks",
                        dir.resolve("cpy").toString(),
                        "--target",
                        "plain",
                        "--package",
                        "com.example.auth",
                        "--out",
                        dir.resolve("gen").toString(),
                        "--emit-json",
                        dir.resolve("mapping.json").toString()),
                m.command());
    }

    @Test
    void runsTheExecutableAndAddsTheSourceRoot(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // A stand-in for the oliviadb command: it records its arguments and writes one source file.
        Path exe = dir.resolve("fake-oliviadb");
        Files.writeString(
                exe,
                "#!/bin/sh\necho \"$@\" > \"" + dir + "/args.txt\"\nmkdir -p \"" + dir
                        + "/gen/p\"\necho 'package p; class A {}' > \"" + dir + "/gen/p/A.java\"\necho done\n");
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        DbdMojo m = mojo(dir, exe.toString());
        m.execute();
        assertTrue(Files.readString(dir.resolve("args.txt")).startsWith("codegen java --dbd "));
        assertTrue(m.project
                .getCompileSourceRoots()
                .contains(new File(dir.resolve("gen").toString()).getPath()));
    }

    @Test
    void aFailureOfTheCommandIsReportedWithItsMessage(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path exe = dir.resolve("failing-oliviadb");
        Files.writeString(exe, "#!/bin/sh\necho 'AUTSUM: copybook X: REDEFINES' >&2\nexit 3\n");
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        MojoExecutionException e = assertThrows(
                MojoExecutionException.class, () -> mojo(dir, exe.toString()).execute());
        assertTrue(e.getMessage().contains("REDEFINES"), e.getMessage());
        assertThrows(
                MojoExecutionException.class,
                () -> mojo(dir, dir.resolve("absent").toString()).execute());
    }
}
