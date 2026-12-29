// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A killed server is no end of a change stream (OliviaDB/oliviadb#1167). */
class ChangesLostLiveTest {
    private static final String SCHEMA = """
            schema tok version 1
            aggregate Box {
              key id: string(20)
              1 name: string(80)
            }
            profile app for service "app" {
              consistency strong
              get Box/{id}
              watch Box/*
            }
            """;

    @TempDir
    Path dir;

    @Test
    void aKilledServerMakesTheStreamsThrowARetryableUnavailable() throws Exception {
        ModelServer server = ModelServer.start(dir, SCHEMA);
        try {
            var builder = OliviaDbClient.builder(URI.create(server.url)).apiKey(ModelServer.KEY);
            if (server.ca != null) {
                builder.caFile(server.ca);
            }
            try (var client = builder.build();
                    var http = client.changeStream(List.of("Box/*"), "now", Duration.ofSeconds(10))) {
                assertTrue(http.startConfirmed());
                server.kill();
                var lost = assertThrows(OliviaDbException.UnavailableException.class, http::hasNext);
                assertTrue(lost.retryable(), lost.toString());
                assertFalse(http.hasNext());
            }
        } finally {
            server.close();
        }
    }

    @Test
    void theNativeStreamThrowsTheSame() throws Exception {
        ModelServer server = ModelServer.start(dir, SCHEMA);
        try {
            Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
            try (var pool = NativePool.tls(
                            List.of(server.nativeHost + ":" + server.nativePort),
                            new NativeClient.TlsOptions().caFile(server.ca),
                            "token",
                            ModelServer.KEY,
                            1);
                    var changes = pool.changes(List.of("Box/*"), "now")) {
                assertTrue(changes.startConfirmed());
                server.kill();
                var lost = assertThrows(OliviaDbException.UnavailableException.class, changes::hasNext);
                assertTrue(lost.retryable(), lost.toString());
            }
        } finally {
            server.close();
        }
    }

    @Test
    void theStreamOfOneConnectionThrowsItToo() throws Exception {
        ModelServer server = ModelServer.start(dir, SCHEMA);
        try {
            Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
            try (var client = NativeClient.connectTls(
                            server.nativeHost,
                            server.nativePort,
                            new NativeClient.TlsOptions().caFile(server.ca),
                            "token",
                            ModelServer.KEY);
                    var changes = client.changes(List.of("Box/*"), "now")) {
                server.kill();
                var lost = assertThrows(OliviaDbException.UnavailableException.class, changes::hasNext);
                assertTrue(lost.retryable(), lost.toString());
            }
        } finally {
            server.close();
        }
    }
}
