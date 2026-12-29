// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.model.processor.ModelProcessor;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The processor writes GraalVM's reachability metadata (the {@code reflect-config.json} format of the GraalVM reference
 * manual, "Reachability Metadata") for every class of the model that is read by reflection.
 */
class NativeImageMetadataTest {
    @TempDir
    Path out;

    @Test
    void theModelsClassesAreListed() throws IOException {
        String source = """
                import com.oliviadb.client.model.Refusal;
                import com.oliviadb.client.schema.Aggregate;
                import com.oliviadb.client.schema.Field;
                import com.oliviadb.client.schema.Key;

                @Aggregate(alreadyExists = Shelf.Taken.class)
                public record Shelf(@Key String id, @Field(number = 1) Shelf.Label label,
                        @Field(number = 2) java.util.Optional<Shelf.Colour> colour) {
                    public record Label(String text) {}
                    public enum Colour { RED }
                    public static class Taken extends RuntimeException {
                        Taken(Refusal r) {}
                    }
                }
                """;
        var file = new SimpleJavaFileObject(URI.create("string:///Shelf.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return source;
            }
        };
        var said = new DiagnosticCollector<JavaFileObject>();
        var task = ToolProvider.getSystemJavaCompiler()
                .getTask(
                        null,
                        null,
                        said,
                        List.of("-d", out.toString(), "-classpath", System.getProperty("java.class.path")),
                        null,
                        List.of(file));
        task.setProcessors(List.of(new ModelProcessor()));
        assertTrue(task.call(), said.getDiagnostics().toString());
        JsonNode config = new ObjectMapper()
                .readTree(Files.readString(
                        out.resolve("META-INF/native-image/oliviadb-model/Shelf/reflect-config.json")));
        Set<String> named = new TreeSet<>();
        config.forEach(c -> named.add(c.path("name").asText()));
        assertEquals(Set.of("Shelf", "Shelf$Label", "Shelf$Colour", "Shelf$Taken"), named);
    }
}
