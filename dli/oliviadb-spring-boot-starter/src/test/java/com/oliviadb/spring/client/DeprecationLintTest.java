// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies deprecated {@link AggregateRepository} in {@code oliviadb-spring-boot-starter} emits a
 * {@code javac -Xlint:deprecation} warning.
 */
class DeprecationLintTest {
    @Test
    void javacEmitsDeprecationWarningForAggregateRepository(@TempDir Path dir) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertTrue(javac != null, "JDK compiler must be available");
        Path probe = dir.resolve("Probe.java");
        Files.writeString(probe, """
                import com.oliviadb.spring.client.AggregateRepository;

                class Probe {
                    Class<?> use() { return AggregateRepository.class; }
                }
                """);
        Path out = dir.resolve("classes");
        Files.createDirectories(out);
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (var fm = javac.getStandardFileManager(diagnostics, null, null)) {
            var task = javac.getTask(
                    new StringWriter(),
                    fm,
                    diagnostics,
                    List.of(
                            "--release",
                            "17",
                            "-proc:none",
                            "-Xlint:deprecation",
                            "-Xlint:removal",
                            "-cp",
                            System.getProperty("java.class.path"),
                            "-d",
                            out.toString()),
                    null,
                    fm.getJavaFileObjectsFromFiles(List.of(probe.toFile())));
            assertTrue(Boolean.TRUE.equals(task.call()), "probe must compile: " + diagnostics.getDiagnostics());
        }
        String text = diagnostics.getDiagnostics().toString();
        assertTrue(
                text.contains("AggregateRepository") && text.contains("deprecated"),
                "expected deprecation warning for AggregateRepository:\n" + text);
    }
}
