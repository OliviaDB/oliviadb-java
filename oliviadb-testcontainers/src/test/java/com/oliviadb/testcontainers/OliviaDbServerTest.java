// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.NativeClient;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The process harness of OliviaDB/oliviadb#119: no Docker, ports from a range, the directory removed at close. */
class OliviaDbServerTest {
    @Test
    void aBadPortRangeAndAMissingBinaryAreRefusedBeforeAnythingStarts() {
        assertThrows(
                IllegalArgumentException.class, () -> OliviaDbServer.builder().ports(30, 20));
        var e = assertThrows(
                java.io.UncheckedIOException.class,
                () -> OliviaDbServer.builder()
                        .binary(Path.of("/nonexistent/oliviadb-server"))
                        .start());
        assertTrue(e.getMessage().startsWith("OliviaDbServer:"), e.getMessage());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+")
    void startsEphemeralInTheGivenRangeAnswersAndLeavesNothingBehind() throws Exception {
        Path dir;
        try (OliviaDbServer s = OliviaDbServer.builder()
                .name("olv-server-it")
                .ports(21100, 21200)
                .start()) {
            assertTrue(s.nativePort() >= 21100 && s.nativePort() < 21200);
            assertEquals("https", s.httpUri().getScheme());
            dir = s.caFile().getParent();
            assertTrue(Files.exists(s.caFile()));
            assertTrue(dir.getFileName().toString().startsWith("olv-server-it-"));
            try (NativeClient c = s.connect()) {
                assertTrue(c != null);
            }
        }
        assertFalse(Files.exists(dir), "the directory is removed at close");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+")
    void aPrincipalOfTheCallersChoiceHoldsTheKey() {
        try (OliviaDbServer s = OliviaDbServer.builder().principal("ledger-svc").start();
                NativeClient c = s.connect()) {
            assertTrue(c != null);
        }
    }
}
