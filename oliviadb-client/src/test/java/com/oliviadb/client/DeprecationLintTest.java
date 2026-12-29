// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies every deprecated symbol in {@code oliviadb-client} emits a {@code javac -Xlint:deprecation}
 * warning (fails without {@code @Deprecated}).
 */
class DeprecationLintTest {
    @Test
    void javacEmitsDeprecationWarningsForEveryDeprecatedClientSymbol(@TempDir Path dir) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertTrue(javac != null, "JDK compiler (ToolProvider.getSystemJavaCompiler) must be available");

        Path probe = dir.resolve("Probe.java");
        Files.writeString(probe, """
                import com.oliviadb.client.dsl.Ref;
                import com.oliviadb.client.dsl.Twin;
                import com.oliviadb.client.v2.Retry;

                class Probe {
                    boolean useRefIsNone(Ref<?> r) { return r.isNone(); }
                    Twin useTwinAt() { return Twin.at(0); }
                    Object useV2Retry() { return Retry.class; }
                }
                """);

        Path out = dir.resolve("classes");
        Files.createDirectories(out);
        StringWriter err = new StringWriter();
        int rc = javac.run(
                null,
                null,
                null,
                "--release",
                "17",
                "-Xlint:deprecation",
                "-cp",
                System.getProperty("java.class.path"),
                "-d",
                out.toString(),
                probe.toString());
        // Capture javac diagnostics explicitly via DiagnosticCollector so we can inspect every warning text.
        var diagnostics = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
        try (var fm = javac.getStandardFileManager(diagnostics, null, null)) {
            var units = fm.getJavaFileObjectsFromFiles(List.of(probe.toFile()));
            var task = javac.getTask(
                    err,
                    fm,
                    diagnostics,
                    List.of(
                            "--release",
                            "17",
                            "-Xlint:deprecation",
                            "-cp",
                            System.getProperty("java.class.path"),
                            "-d",
                            out.toString()),
                    null,
                    units);
            assertTrue(
                    Boolean.TRUE.equals(task.call()),
                    "deprecated probe must still compile: " + diagnostics.getDiagnostics());
        }
        assertTrue(rc == 0, "probe compilation must succeed");

        StringBuilder all = new StringBuilder();
        for (var d : diagnostics.getDiagnostics()) {
            all.append(d.getKind()).append(": ").append(d.getMessage(null)).append('\n');
        }
        String text = all.toString();
        for (String sym : List.of("isNone()", "at(int)", "Retry")) {
            assertTrue(
                    text.contains(sym) && text.contains("deprecated"),
                    "expected javac deprecation warning for " + sym + ", got:\n" + text);
        }
    }

    /** The Spring integrations take these classes and have no other way yet: a mark would name no replacement. */
    @Test
    void theClassesTheSpringIntegrationsNeedAreNotDeprecated() {
        for (Class<?> c : List.of(
                com.oliviadb.client.dsl.Db.class,
                com.oliviadb.client.dsl.HttpDb.class,
                com.oliviadb.client.dsl.NativeDb.class)) {
            assertTrue(!c.isAnnotationPresent(Deprecated.class), c.getName() + " is marked deprecated");
        }
    }

    @Test
    void api1CodeGeneratedBy070CompilesAndRunsAgainst071(@TempDir Path dir) throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertTrue(javac != null, "JDK compiler must be available");
        Path srcDir = dir.resolve("src");
        Path pkgDir = srcDir.resolve("com/oliviadb/gen/compat/app");
        Files.createDirectories(pkgDir);
        List<Path> files = new java.util.ArrayList<>();
        for (String name : List.of(
                "package-info.java",
                "Note.java",
                "NotePath.java",
                "NotePattern.java",
                "NotePatternColl.java",
                "NoteColl.java",
                "CompatDb.java")) {
            try (var in =
                    getClass().getResourceAsStream("/compat_070_api1/com/oliviadb/gen/compat/app/" + name + ".txt")) {
                assertTrue(in != null, "missing 0.7.0 fixture " + name);
                Path dst = pkgDir.resolve(name);
                Files.write(dst, in.readAllBytes());
                files.add(dst);
            }
        }
        Path runner = srcDir.resolve("CompatRunner.java");
        Files.writeString(runner, """
                import com.fasterxml.jackson.databind.JsonNode;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import com.fasterxml.jackson.databind.node.ArrayNode;
                import com.fasterxml.jackson.databind.node.ObjectNode;
                import com.oliviadb.client.JsonTransport;
                import com.oliviadb.gen.compat.app.CompatDb;
                import com.oliviadb.gen.compat.app.Note;
                import java.util.LinkedHashMap;
                import java.util.Map;

                public class CompatRunner {
                    public static void run() {
                        ObjectMapper om = new ObjectMapper();
                        Map<String, String> store = new LinkedHashMap<>();
                        String layout = CompatDb.LAYOUTS.get("Note");
                        JsonTransport fake = (method, path, body) -> {
                            if ("POST".equals(method) && path.startsWith("/v1/aggregates/Note/")) {
                                String id = path.substring("/v1/aggregates/Note/".length());
                                JsonNode b = om.valueToTree(body);
                                store.put(id, b.path("fields").path("body").asText());
                                ObjectNode r = om.createObjectNode();
                                r.put("path", "Note/" + id);
                                r.put("version", "1");
                                return r;
                            }
                            if ("GET".equals(method) && path.startsWith("/v1/aggregates/Note/")) {
                                String id = path.substring("/v1/aggregates/Note/".length());
                                ObjectNode r = om.createObjectNode();
                                r.put("path", "Note/" + id);
                                r.put("type", "Note");
                                r.set("key", om.createObjectNode().put("id", id));
                                r.set("fields", om.createObjectNode().put("body", store.get(id)));
                                r.put("layout", layout);
                                r.put("version", "1");
                                return r;
                            }
                            if ("GET".equals(method) && path.startsWith("/v1/aggregates/Note")) {
                                ArrayNode nodes = om.createArrayNode();
                                for (var e : store.entrySet()) {
                                    ObjectNode n = om.createObjectNode();
                                    n.put("path", "Note/" + e.getKey());
                                    n.put("type", "Note");
                                    n.set("key", om.createObjectNode().put("id", e.getKey()));
                                    n.set("fields", om.createObjectNode().put("body", e.getValue()));
                                    n.put("layout", layout);
                                    nodes.add(n);
                                }
                                ObjectNode r = om.createObjectNode();
                                r.set("nodes", nodes);
                                r.putNull("next");
                                r.put("version", "1");
                                return r;
                            }
                            throw new AssertionError("unexpected " + method + " " + path);
                        };
                        CompatDb db = new CompatDb(fake);
                        db.insert(Note.all(), new Note.New("n1", "hello from 0.7.0"));
                        Note got = db.get(Note.key("n1")).send();
                        if (!"n1".equals(got.id()) || !"hello from 0.7.0".equals(got.body())) {
                            throw new AssertionError("unexpected note: " + got);
                        }
                        var page = db.list(Note.all()).send();
                        if (page.nodes().size() != 1 || !"hello from 0.7.0".equals(page.nodes().get(0).body())) {
                            throw new AssertionError("unexpected page: " + page);
                        }
                    }
                }
                """);
        files.add(runner);

        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        var diagnostics = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
        try (var fm = javac.getStandardFileManager(diagnostics, null, null)) {
            var task = javac.getTask(
                    new StringWriter(),
                    fm,
                    diagnostics,
                    List.of("--release", "17", "-cp", System.getProperty("java.class.path"), "-d", classes.toString()),
                    null,
                    fm.getJavaFileObjectsFromFiles(
                            files.stream().map(Path::toFile).toList()));
            assertTrue(
                    Boolean.TRUE.equals(task.call()),
                    "0.7.0 generated API 1 must compile: " + diagnostics.getDiagnostics());
        }
        try (var cl = new java.net.URLClassLoader(
                new java.net.URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> cls = cl.loadClass("CompatRunner");
            cls.getMethod("run").invoke(null);
        }
    }
}
