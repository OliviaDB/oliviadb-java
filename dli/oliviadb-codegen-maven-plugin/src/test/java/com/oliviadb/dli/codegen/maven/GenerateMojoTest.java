// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.codegen.maven;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;

class GenerateMojoTest {
    @Test
    void writesRecordsAndAddsTheSourceRoot() throws Exception {
        Path dir = Files.createTempDirectory("oliviadb-mojo");
        Path cat = dir.resolve("catalog.json");
        Files.writeString(cat, """
            {"segments": [], "databases": [{"dbd": "PARTDB", "segments": [
              {"name": "PART", "parent": null, "bytes": 10, "key": "PNO",
               "fields": [{"name": "PNO", "offset": 0, "len": 6, "type": "C", "seq": true},
                          {"name": "QTY", "offset": 6, "len": 4, "type": "F", "seq": null}]}]}]}
            """);
        GenerateMojo m = new GenerateMojo();
        m.catalog = cat.toFile();
        m.packageName = "com.example.parts";
        m.outputDirectory = dir.resolve("gen").toFile();
        m.project = new MavenProject();
        m.execute();
        String src = Files.readString(dir.resolve("gen/com/example/parts/partdb/Part.java"));
        assertTrue(src.contains("@Key @Field(name = \"PNO\", offset = 0, length = 6) String pno"), src);
        assertTrue(
                src.contains("@Field(name = \"QTY\", offset = 6, length = 4, type = FieldType.BINARY) long qty"), src);
        assertTrue(m.project
                .getCompileSourceRoots()
                .contains(new File(dir.resolve("gen").toString()).getPath()));
    }
}
