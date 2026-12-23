// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.oliviadb.client.OliviaDbClient;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The source task across a graceful restart of a real server ({@code OLIVIADB_SERVER_BIN}; skipped
 * without it): SIGTERM while the stream is open, then the server again over the same data. The task
 * goes on by itself, and every change arrives once (OliviaDB/oliviadb#939).
 */
class SourceRestartTest {
    @TempDir
    Path dir;

    private Process start(String bin) throws Exception {
        return new ProcessBuilder(bin, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(
                        dir.resolve("server.log").toFile()))
                .start();
    }

    private static void put(OliviaDbClient db, String id) throws Exception {
        for (int i = 0; ; i++) {
            try {
                db.request("PUT", "/v1/aggregates/Shelf/" + id, Map.of("fields", Map.of("label", id, "count", 1)));
                return;
            } catch (com.oliviadb.client.OliviaDbException.UnavailableException e) {
                if (i == 100) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
    }

    private static void await(OliviaDbSourceTask task, List<String> paths, int n) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (paths.size() < n && System.nanoTime() < until) {
            var records = task.poll();
            if (records != null) {
                records.forEach(r -> paths.add((String) r.key()));
            }
        }
    }

    @Test
    void theTaskGoesOnAfterTheServerWasStoppedAndStarted() throws Exception {
        String bin = System.getenv("OLIVIADB_SERVER_BIN");
        assumeTrue(bin != null, "OLIVIADB_SERVER_BIN not set: restart test skipped");
        int port;
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        Files.copy(Path.of("..", "tools", "sdk.olv"), dir.resolve("sdk.olv"));
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("k".getBytes()));
        Files.writeString(
                dir.resolve("config.json"),
                "{\"listen\": \"127.0.0.1:" + port
                        + "\", \"dir\": \"data\", \"schema\": \"sdk.olv\", \"api_keys\": [{\"sha256\": \"" + hash
                        + "\", \"tenant\": \"acme\", \"principal\": \"sdk-agent\", \"profiles\": [\"read\", \"memory\"]}]}");
        String url = "http://127.0.0.1:" + port;
        var db = OliviaDbClient.builder(URI.create(url)).apiKey("k").build();
        Process server = start(bin);
        var task = new OliviaDbSourceTask();
        try {
            put(db, "before");
            task.start(Fixtures.props(
                    "oliviadb.url", url,
                    "oliviadb.api.key", "k",
                    "oliviadb.source.paths", "Shelf/*",
                    "oliviadb.source.from", "start",
                    "oliviadb.source.reconnect.backoff.ms", "200"));
            var paths = new ArrayList<String>();
            await(task, paths, 1);
            server.destroy(); // SIGTERM
            assertTrue(server.waitFor(30, TimeUnit.SECONDS), "the server drains and exits");
            server = start(bin);
            put(db, "after");
            await(task, paths, 2);
            assertEquals(List.of("Shelf/before", "Shelf/after"), paths);
        } finally {
            task.stop();
            server.destroy();
            server.waitFor(30, TimeUnit.SECONDS);
        }
    }
}
