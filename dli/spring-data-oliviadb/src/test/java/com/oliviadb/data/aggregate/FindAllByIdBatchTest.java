// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.ShelfColl;
import com.oliviadb.spring.client.AggregateTemplate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#359 (java 17): {@code findAllById} reads the roots with {@code batchGet}, one
 * request of at most 100 paths (spec {@code native-protocol.md} 4.4: "one item per path ... a path
 * that fails fails alone"), not one request per id. Expected values: the request count follows
 * from the 100-path limit; a 404 item is a missing root, left out.
 */
@SuppressWarnings("deprecation") // tests API 1 dsl.Db
class FindAllByIdBatchTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static AggregateMapping<Shelf, String> plainMapping() {
        return AggregateMapping.of(
                Shelf.class,
                String.class,
                "id",
                Shelf::id,
                Shelf::key,
                new ShelfColl(),
                row -> new NewShelf(row.id(), row.label(), row.count()));
    }

    private static JsonNode answer(JsonNode body) {
        ObjectNode out = JSON.createObjectNode();
        out.put("version", "12");
        var results = out.putArray("results");
        for (JsonNode p : body.get("paths")) {
            String path = p.asText();
            ObjectNode r = results.addObject();
            r.put("path", path);
            if (path.endsWith("/gone")) {
                r.put("status", 404);
                r.putObject("error")
                        .put("status", 404)
                        .put("detail", "not found")
                        .put("retryable", false);
                continue;
            }
            r.put("status", 200);
            ObjectNode n = r.putObject("node");
            n.put("path", path);
            n.put("type", "Shelf");
            n.putObject("key").put("id", path.substring("Shelf/".length()));
            n.putObject("fields").put("label", "L").put("count", 7);
            n.put("layout", Shelf.TYPE.layout());
            n.put("version", "9");
        }
        return out;
    }

    @Test
    void readsManyRootsWithBatchGetInChunksOfAHundred() {
        OliviaDbClient client = mock(OliviaDbClient.class);
        when(client.request(eq("POST"), eq("/v1/aggregates:batchGet"), any()))
                .thenAnswer(i -> answer(JSON.valueToTree(i.getArgument(2))));
        var repo = new SimpleAggregateRepository<>(plainMapping(), new AggregateTemplate<>(new Db(client)), null);
        var ids = new ArrayList<String>();
        for (int i = 0; i < 150; i++) {
            ids.add("s" + i);
        }
        ids.add(100, "gone");
        List<Shelf> found = repo.findAllById(ids);
        assertThat(found).hasSize(150);
        assertThat(found.get(0).id()).isEqualTo("s0");
        assertThat(found.get(149).id()).isEqualTo("s149");
        verify(client, times(2)).request(eq("POST"), eq("/v1/aggregates:batchGet"), any());
        verify(client, never()).request(eq("GET"), anyString(), any());
    }

    /**
     * OliviaDB/oliviadb#359 (java 18): the two {@code Page} types of one interface end with
     * {@code findAllAfter} deprecated for {@code findAll(ScrollPosition, Limit)} (Spring Data's
     * {@code Window}, the scrolling API of Spring Data Commons).
     */
    @Test
    void findAllAfterIsDeprecatedForScrolling() throws Exception {
        assertThat(AggregateRepository.class
                        .getMethod("findAllAfter", String.class, int.class)
                        .isAnnotationPresent(Deprecated.class))
                .isTrue();
        assertThat(AggregateRepository.class
                        .getMethod("findAllAfter", String.class, int.class, long.class)
                        .isAnnotationPresent(Deprecated.class))
                .isTrue();
        // Also verify javac -Xlint:deprecation warns on callers of both overloads (Refs OliviaDB/oliviadb#975).
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertThat(javac).isNotNull();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("oliviadb-sdata-dep-");
        try {
            java.nio.file.Path probe = dir.resolve("Probe.java");
            java.nio.file.Files.writeString(probe, """
                    import com.oliviadb.data.aggregate.AggregateRepository;
                    class Probe {
                        void call(AggregateRepository<Object, String> r) {
                            r.findAllAfter(null, 10);
                            r.findAllAfter(null, 10, 1L);
                        }
                    }
                    """);
            java.nio.file.Path out = dir.resolve("classes");
            java.nio.file.Files.createDirectories(out);
            var diagnostics = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
            try (var fm = javac.getStandardFileManager(diagnostics, null, null)) {
                var task = javac.getTask(
                        new java.io.StringWriter(),
                        fm,
                        diagnostics,
                        java.util.List.of(
                                "--release",
                                "17",
                                "-Xlint:deprecation",
                                "-cp",
                                System.getProperty("java.class.path"),
                                "-d",
                                out.toString()),
                        null,
                        fm.getJavaFileObjectsFromFiles(java.util.List.of(probe.toFile())));
                assertThat(task.call()).isTrue();
            }
            String text = diagnostics.getDiagnostics().toString();
            assertThat(text).contains("findAllAfter").contains("deprecated");
        } finally {
            try (var s = java.nio.file.Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> p.toFile().delete());
            }
        }
    }
}
