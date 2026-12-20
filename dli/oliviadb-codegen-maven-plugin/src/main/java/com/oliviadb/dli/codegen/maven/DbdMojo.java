// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.codegen.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * {@code oliviadb-codegen:generate-dbd}: segment records, repositories and PSB access classes
 * from DBD and PSB sources and the COBOL copybooks of their segments, by running {@code oliviadb
 * codegen java} (the OliviaDB command line, which reads the DBD, PSB and COBOL sources). The
 * generated sources are added to the compile source roots; the mapping description
 * ({@code oliviadb-dli-mapping/1}) is written to {@code mappingFile} when it is set.
 */
@Mojo(name = "generate-dbd", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true)
public class DbdMojo extends AbstractMojo {
    /** The {@code oliviadb} executable. */
    @Parameter(defaultValue = "oliviadb")
    String executable;

    /** Directories (or files) of DBDGEN sources, {@code *.dbd}. */
    @Parameter(required = true)
    List<File> dbd;

    /** Directories (or files) of PSBGEN sources, {@code *.psb}. */
    @Parameter
    List<File> psb;

    /** Directories of copybooks; a member is a segment's I/O area by its name or by the map. */
    @Parameter
    List<File> copybooks;

    /** The copybook map (default {@code copybooks.json} in a copybook directory). */
    @Parameter
    File copybookMap;

    /** {@code spring-boot-4} (default) or {@code plain}. */
    @Parameter(defaultValue = "spring-boot-4")
    String target;

    /** Package of the generated classes; one subpackage per DBD. */
    @Parameter(required = true)
    String packageName;

    @Parameter(defaultValue = "${project.build.directory}/generated-sources/oliviadb")
    File outputDirectory;

    /** Where to write the mapping description, if wanted. */
    @Parameter
    File mappingFile;

    /** The COBOL parse service command ({@code OLIVIADB_COBOL_PARSER}), needed when copybooks are read. */
    @Parameter
    String cobolParser;

    @Parameter(defaultValue = "${project}", readonly = true)
    MavenProject project;

    List<String> command() {
        List<String> c = new ArrayList<>(List.of(executable, "codegen", "java"));
        for (File f : dbd) {
            c.addAll(List.of("--dbd", f.getPath()));
        }
        if (psb != null) {
            for (File f : psb) {
                c.addAll(List.of("--psb", f.getPath()));
            }
        }
        if (copybooks != null) {
            for (File f : copybooks) {
                c.addAll(List.of("--copybooks", f.getPath()));
            }
        }
        if (copybookMap != null) {
            c.addAll(List.of("--copybook-map", copybookMap.getPath()));
        }
        c.addAll(List.of("--target", target, "--package", packageName, "--out", outputDirectory.getPath()));
        if (mappingFile != null) {
            c.addAll(List.of("--emit-json", mappingFile.getPath()));
        }
        return c;
    }

    @Override
    public void execute() throws MojoExecutionException {
        ProcessBuilder pb = new ProcessBuilder(command()).redirectErrorStream(true);
        if (cobolParser != null) {
            pb.environment().put("OLIVIADB_COBOL_PARSER", cobolParser);
        }
        try {
            Process p = pb.start();
            String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (p.waitFor() != 0) {
                throw new MojoExecutionException("oliviadb codegen java failed: " + text);
            }
            getLog().info("oliviadb-codegen: " + text);
        } catch (IOException e) {
            throw new MojoExecutionException("oliviadb-codegen: cannot run " + executable + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("oliviadb-codegen: interrupted", e);
        }
        if (project != null) {
            project.addCompileSourceRoot(outputDirectory.getPath());
        }
    }
}
