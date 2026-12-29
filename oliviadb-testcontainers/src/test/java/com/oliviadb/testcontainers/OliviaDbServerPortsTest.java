// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link OliviaDbServer} tries other ports when a chosen one is taken before the server binds it. The server here
 * is a script that always says so.
 */
@DisabledOnOs(OS.WINDOWS)
class OliviaDbServerPortsTest {
    @TempDir
    Path dir;

    private Path script() throws IOException {
        Path binary = dir.resolve("server");
        Files.writeString(
                binary,
                "#!/bin/sh\necho run >> '" + dir.resolve("runs") + "'\necho 'fatal: Address already in use'\nexit 1\n");
        assertTrue(binary.toFile().setExecutable(true));
        return binary;
    }

    private int started() throws IOException {
        return Files.readAllLines(dir.resolve("runs")).size();
    }

    @Test
    void chosenPortsAreTriedThreeTimes() throws IOException {
        var server = OliviaDbServer.builder().binary(script());
        var e = assertThrows(IllegalStateException.class, server::start);
        assertTrue(e.getMessage().contains("Address already in use"), e.getMessage());
        assertEquals(3, started());
    }

    @Test
    void aRangeOfTwoPortsFailsAtOnce() throws IOException {
        var server = OliviaDbServer.builder().binary(script()).ports(29994, 29996);
        var e = assertThrows(IllegalStateException.class, server::start);
        assertTrue(e.getMessage().contains("ports(29994, 29996) you gave is in use"), e.getMessage());
        assertEquals(1, started());
    }
}
