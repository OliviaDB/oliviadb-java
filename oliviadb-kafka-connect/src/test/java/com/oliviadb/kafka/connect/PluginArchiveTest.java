// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;

/**
 * The plugin archive (src/assembly/plugin.xml) that a Connect worker's plugin.path takes: it holds the
 * connector jar, oliviadb-client and its dependencies, and none of what the worker provides.
 * Runs in the verify phase, after the archive is built.
 */
class PluginArchiveTest {

    private static List<String> entries() throws IOException {
        String archive = System.getProperty("plugin.archive");
        assertNotNull(archive, "plugin.archive is set by the pom's plugin-archive execution");
        assertTrue(Files.exists(Path.of(archive)), "built by package: " + archive);
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(archive)) {
            zip.stream().filter(e -> !e.isDirectory()).map(ZipEntry::getName).forEach(names::add);
        }
        return names;
    }

    private static boolean has(List<String> names, String prefix) {
        return names.stream().anyMatch(n -> n.substring(n.lastIndexOf('/') + 1).startsWith(prefix));
    }

    @Test
    void holdsTheConnectorTheClientAndItsDependencies() throws IOException {
        List<String> names = entries();
        String version = System.getProperty("plugin.version");
        assertTrue(has(names, "oliviadb-kafka-connect-" + version + ".jar"), names.toString());
        assertTrue(has(names, "oliviadb-client-"), names.toString());
        assertTrue(has(names, "jackson-databind-"), names.toString());
        assertTrue(has(names, "jackson-core-"), names.toString());
    }

    @Test
    void holdsNothingTheWorkerProvides() throws IOException {
        for (String n : entries()) {
            String file = n.substring(n.lastIndexOf('/') + 1);
            assertFalse(file.startsWith("kafka-"), n);
            assertFalse(file.startsWith("connect-"), n);
        }
    }

    @Test
    void everyFileSitsInOneDirectoryNamedAfterTheRelease() throws IOException {
        String dir = "oliviadb-kafka-connect-" + System.getProperty("plugin.version") + "/";
        for (String n : entries()) {
            assertTrue(n.startsWith(dir), n);
            assertEquals(-1, n.indexOf('/', dir.length()), "flat: " + n);
        }
    }
}
