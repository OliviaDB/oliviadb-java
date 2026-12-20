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

    // Names of core docs/identity-access.md: key scopes read, write, admin; "profiles" and "memory" are deprecated.
    @Test
    void keysAreWrittenWithTheScopesOfThe06Configuration() {
        String key = OliviaDbServer.builder().config(1, 2, "k");
        assertTrue(key.contains("\"scopes\":[\"read\",\"write\"]"), key);
        assertFalse(key.contains("profiles"), key);
        assertTrue(OliviaDbServer.builder().scopes("read").config(1, 2, "k").contains("\"scopes\":[\"read\"]"));
        OliviaDbContainer db = new OliviaDbContainer("img").withKey("a", java.util.Map.of());
        db.withKey("test", "b", java.util.Map.of(), java.util.List.of("read", "write", "admin"));
        String cfg = db.config();
        assertTrue(cfg.contains("\"scopes\":[\"read\",\"write\"]"), cfg);
        assertTrue(cfg.contains("\"scopes\":[\"read\",\"write\",\"admin\"]"), cfg);
        assertFalse(cfg.contains("profiles"), cfg);
    }

    @Test
    void theReadinessWaitIsAnOptionAndTheMessageNamesIt() throws Exception {
        Path stub = Files.createTempFile("olv-stub", ".sh");
        try {
            Files.writeString(stub, "#!/bin/sh\nsleep 5\n");
            stub.toFile().setExecutable(true);
            var e = assertThrows(
                    IllegalStateException.class,
                    () -> OliviaDbServer.builder()
                            .binary(stub)
                            .name("olv-ready")
                            .ports(40100, 40200)
                            .readyTimeout(java.time.Duration.ofMillis(300))
                            .start());
            assertTrue(e.getMessage().contains("not listening after 0.3 s"), e.getMessage());
        } finally {
            Files.deleteIfExists(stub);
        }
    }
}
