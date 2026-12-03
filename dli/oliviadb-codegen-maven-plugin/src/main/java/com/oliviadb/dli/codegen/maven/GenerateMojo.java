// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.codegen.maven;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.dli.codegen.Generator;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * {@code oliviadb-codegen:generate}: Java records for the segments of a semantic catalog
 * ({@code oliviadb-catalog} JSON) into generated sources, added to the compile source roots.
 */
@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true)
public class GenerateMojo extends AbstractMojo {
    /** The catalog: oliviadb-catalog's JSON output. */
    @Parameter(required = true)
    File catalog;

    /** Package of the records; one subpackage per DBD. */
    @Parameter(required = true)
    String packageName;

    @Parameter(defaultValue = "${project.build.directory}/generated-sources/oliviadb")
    File outputDirectory;

    @Parameter(defaultValue = "${project}", readonly = true)
    MavenProject project;

    @Override
    public void execute() throws MojoExecutionException {
        try {
            Generator g = new Generator(packageName);
            g.generate(new ObjectMapper().readTree(Files.readString(catalog.toPath())));
            int n = g.write(outputDirectory.toPath()).size();
            getLog().info("oliviadb-codegen: " + n + " segment records from " + catalog + " in " + outputDirectory);
        } catch (IOException e) {
            throw new MojoExecutionException("oliviadb-codegen: " + e.getMessage(), e);
        }
        if (project != null) {
            project.addCompileSourceRoot(outputDirectory.getPath());
        }
    }
}
