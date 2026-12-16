// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.RootBatches;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Loads NDJSON test fixtures through {@code POST /v1/txn}, matching the fixture format of Rust's
 * {@code oliviadb-embedded} ({@code docs/testing.md}): one JSON transaction operation per line
 * ({@code {"op":"insert","path":"Shelf/s1","fields":{...}}}), skipping blank lines and lines
 * starting with {@code #}.
 *
 * <p>Operations are sent in batches of at most {@link #DEFAULT_BATCH_SIZE} (or a caller-supplied
 * batch size, matching the profile's {@code txn scope cross max N records} bound) so that seed
 * data passes through the same schema checks and access profile grants as production writes. A
 * refused batch applies none of its operations and throws an exception naming its first line.
 * Under the default {@code txn scope aggregate} a transaction may write one aggregate record only: a
 * batch of several roots is refused (403, nothing applied) and is then sent as one transaction for
 * each run of the same root.
 */
public final class OliviaDbFixtures {
    /** Default operations per transaction (matches the server's default {@code txn scope cross} bound). */
    public static final int DEFAULT_BATCH_SIZE = 16;

    private static final ObjectMapper JSON = new ObjectMapper();

    private OliviaDbFixtures() {}

    /** Seed from an NDJSON file using {@link #DEFAULT_BATCH_SIZE} operations per transaction. */
    public static int loadNdjson(OliviaDbClient client, Path fixture) {
        return loadNdjson(client, fixture, DEFAULT_BATCH_SIZE);
    }

    /** Seed from an NDJSON file using at most {@code batchSize} operations per transaction. */
    public static int loadNdjson(OliviaDbClient client, Path fixture, int batchSize) {
        Objects.requireNonNull(fixture, "fixture path must not be null");
        try {
            return loadNdjson(client, Files.readString(fixture, StandardCharsets.UTF_8), batchSize);
        } catch (IOException e) {
            throw new UncheckedIOException("fixture " + fixture + ": " + e.getMessage(), e);
        }
    }

    /** Seed from NDJSON text using {@link #DEFAULT_BATCH_SIZE} operations per transaction. */
    public static int loadNdjson(OliviaDbClient client, String ndjson) {
        return loadNdjson(client, ndjson, DEFAULT_BATCH_SIZE);
    }

    /** Seed from NDJSON text using at most {@code batchSize} operations per transaction. */
    public static int loadNdjson(OliviaDbClient client, String ndjson, int batchSize) {
        Objects.requireNonNull(client, "client must not be null");
        Objects.requireNonNull(ndjson, "ndjson must not be null");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1, got " + batchSize);
        }
        List<JsonNode> ops = new ArrayList<>();
        List<Integer> lineOf = new ArrayList<>();
        String[] lines = ndjson.split("\r?\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int lineNo = i + 1;
            JsonNode op;
            try {
                op = JSON.readTree(trimmed);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("fixture line " + lineNo + ": " + e.getOriginalMessage(), e);
            }
            if (op == null || !op.isObject()) {
                throw new IllegalArgumentException("fixture line " + lineNo + ": an operation must be a JSON object");
            }
            ops.add(op);
            lineOf.add(lineNo);
        }
        // The default `txn scope aggregate` refuses a transaction that writes two aggregate records
        // (403, nothing applied): a batch of several roots is then sent as one transaction for each
        // run of the same root, and later batches are cut that way at once (OliviaDB/oliviadb#269).
        List<String> paths = new ArrayList<>();
        ops.forEach(o -> paths.add(o.path("path").asText("")));
        AtomicBoolean byRoot = new AtomicBoolean();
        for (int i = 0; i < ops.size(); i += batchSize) {
            for (RootBatches.Result r : RootBatches.send(
                    paths,
                    i,
                    Math.min(i + batchSize, ops.size()),
                    (a, b) -> client.request("POST", "/v1/txn", Map.of("ops", List.copyOf(ops.subList(a, b)))),
                    byRoot,
                    true)) {
                if (r.error() instanceof OliviaDbException e) {
                    throw new IllegalStateException(
                            "fixture lines from " + lineOf.get(r.start()) + ": " + e.status() + " " + e.getMessage(),
                            e);
                }
                if (r.error() != null) {
                    throw r.error();
                }
            }
        }
        return ops.size();
    }
}
