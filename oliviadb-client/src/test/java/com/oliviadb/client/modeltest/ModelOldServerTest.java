// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.EntityDb;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * A released server without the capabilities the model needs (0.6.13): {@code OLIVIADB_OLD_SERVER_URL}, its key and,
 * for the native protocol, {@code OLIVIADB_OLD_SERVER_NATIVE} (host:port); {@code OLIVIADB_OLD_SERVER_CA} where the
 * server has a certificate of its own.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_OLD_SERVER_URL", matches = ".+")
class ModelOldServerTest {
    private static final String NEEDS = "the model needs a server with read.fetch, txn.idempotency-lookup";

    @Test
    void openSaysWhichCapabilityIsMissing() {
        var builder = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_OLD_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_OLD_SERVER_KEY"));
        String ca = System.getenv("OLIVIADB_OLD_SERVER_CA");
        if (ca != null) {
            builder.caFile(Path.of(ca));
        }
        try (var client = builder.build()) {
            var e = assertThrows(IllegalStateException.class, () -> EntityDb.open(client, "bank", 1, Bank.CLASSES));
            assertEquals(NEEDS, e.getMessage());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_OLD_SERVER_NATIVE", matches = ".+")
    void overTheNativeProtocolOpenSaysItToo() {
        var options = new NativeClient.TlsOptions().caFile(Path.of(System.getenv("OLIVIADB_OLD_SERVER_CA")));
        try (var pool = NativePool.tls(
                List.of(System.getenv("OLIVIADB_OLD_SERVER_NATIVE")),
                options,
                "token",
                System.getenv("OLIVIADB_OLD_SERVER_KEY"),
                1)) {
            var e = assertThrows(IllegalStateException.class, () -> EntityDb.open(pool, "bank", 1, Bank.CLASSES));
            assertEquals(NEEDS, e.getMessage());
        }
    }
}
