// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.maven;

import com.oliviadb.client.schema.SchemaEmitter;
import com.oliviadb.client.schema.SchemaException;
import com.oliviadb.client.schema.SchemaTools;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/**
 * {@code oliviadb:schema}: writes the {@code .olv} schema of the annotated classes
 * ({@code com.oliviadb.client.schema}), and, with {@code deployed}, shows the plan against the
 * deployed schema ({@code oliviadb schema plan}) and fails on a breaking change.
 *
 * <p>With {@code devDeployTarget} <b>and</b> {@code -Doliviadb.devAutoDeploy=true} (both are
 * needed; neither is on by default) it also writes the schema to that file when the plan accepts
 * it: development only. Production deploys through plan and a reviewed deploy.
 */
@Mojo(
        name = "schema",
        defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        requiresDependencyResolution = ResolutionScope.COMPILE)
public class SchemaMojo extends AbstractMojo {
    /** The schema's name. */
    @Parameter(property = "oliviadb.schemaName", required = true)
    String schemaName;

    /** The schema's version; each deployed one takes a higher number. */
    @Parameter(property = "oliviadb.schemaVersion", required = true)
    int schemaVersion;

    /** The annotated classes ({@code @Aggregate}, {@code @Child}, with {@code @Index} and {@code @Profile}). */
    @Parameter(required = true)
    List<String> classes;

    /** The build directory, where the default output file goes. */
    @Parameter(defaultValue = "${project.build.directory}", readonly = true)
    File buildDirectory;

    /**
     * Where the {@code .olv} goes (default: {@code oliviadb/SCHEMANAME.olv} in the build directory;
     * the name is the configured {@code schemaName}, which a default value expression could not see
     * when it is set in the POM and not as a property).
     */
    @Parameter(property = "oliviadb.outputFile")
    File outputFile;

    /** A deployed schema file or store to plan against; no plan when unset. */
    @Parameter(property = "oliviadb.deployed")
    File deployed;

    /** The {@code oliviadb} command (default: {@code OLIVIADB_CLI}, else {@code oliviadb} on the path). */
    @Parameter(property = "oliviadb.cli")
    String oliviadb;

    /** Development only: the file a development server names as its schema; see the class description. */
    @Parameter(property = "oliviadb.devDeployTarget")
    File devDeployTarget;

    /** The explicit opt-in of the development-only deploy. Off by default. */
    @Parameter(property = "oliviadb.devAutoDeploy", defaultValue = "false")
    boolean devAutoDeploy;

    @Parameter(defaultValue = "${project.compileClasspathElements}", readonly = true)
    List<String> classpath;

    @Parameter(property = "oliviadb.skip", defaultValue = "false")
    boolean skip;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("oliviadb schema: skipped");
            return;
        }
        try (URLClassLoader loader = loader()) {
            List<Class<?>> cs = new ArrayList<>();
            for (String c : classes) {
                cs.add(Class.forName(c, true, loader));
            }
            String olv = SchemaEmitter.emit(schemaName, schemaVersion, cs.toArray(new Class<?>[0]));
            if (outputFile == null) {
                outputFile = new File(new File(buildDirectory, "oliviadb"), schemaName + ".olv");
            }
            File parent = outputFile.getParentFile();
            if (parent != null) {
                Files.createDirectories(parent.toPath());
            }
            Files.writeString(outputFile.toPath(), olv, StandardCharsets.UTF_8);
            getLog().info("oliviadb schema: wrote " + outputFile);
            if (deployed != null) {
                SchemaTools.Plan p = SchemaTools.plan(olv, deployed.toPath(), oliviadb);
                List<String> refused = new ArrayList<>();
                for (String l : p.text().split("\n")) {
                    if (l.isEmpty()) {
                        continue;
                    }
                    if (l.startsWith("REFUSED") || l.startsWith("plan refused")) {
                        getLog().error("oliviadb schema plan: " + l);
                        refused.add(l);
                    } else if (l.startsWith("warn") || l.startsWith("warning")) {
                        getLog().warn("oliviadb schema plan: " + l);
                    } else {
                        getLog().info("oliviadb schema plan: " + l);
                    }
                }
                if (p.code() != 0) {
                    String detail = refused.isEmpty() ? "" : ": " + String.join("; ", refused);
                    throw new MojoFailureException(
                            "oliviadb schema plan refused the change (exit code " + p.code() + ")" + detail);
                }
            }
            if (devDeployTarget != null) {
                if (!devAutoDeploy) {
                    getLog().info(
                                    "oliviadb schema: devDeployTarget is set but oliviadb.devAutoDeploy is not true: not deployed");
                } else {
                    getLog().warn("oliviadb schema: DEV-ONLY auto-deploy to " + devDeployTarget);
                    try {
                        boolean wrote = SchemaTools.deployDevOptedIn(olv, devDeployTarget.toPath(), oliviadb);
                        getLog().info(wrote ? "oliviadb schema: deployed" : "oliviadb schema: nothing changed");
                    } catch (SchemaException.DeployRefused e) {
                        throw new MojoFailureException(e.getMessage(), e);
                    }
                }
            }
        } catch (ClassNotFoundException e) {
            throw new MojoExecutionException(
                    "oliviadb schema: class " + e.getMessage() + " is not on the project's compile classpath: the goal"
                            + " reads compiled classes, so compile first (mvn compile oliviadb:schema), or run it in the"
                            + " build, where it is bound to process-classes",
                    e);
        } catch (IOException | SchemaException e) {
            if (e instanceof SchemaException.DeployRefused) {
                throw new MojoFailureException(e.getMessage(), e);
            }
            throw new MojoExecutionException("oliviadb schema: " + e, e);
        }
    }

    /** The project's classes, with the plugin's loader as parent so the annotations are the plugin's. */
    private URLClassLoader loader() throws IOException {
        List<URL> urls = new ArrayList<>();
        for (String e : classpath == null ? List.<String>of() : classpath) {
            urls.add(new File(e).toURI().toURL());
        }
        return new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader());
    }
}
