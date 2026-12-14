// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
        List<JsonNode> batch = new ArrayList<>(batchSize);
        int firstLine = 0;
        int applied = 0;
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
            if (batch.isEmpty()) {
                firstLine = lineNo;
            }
            batch.add(op);
            if (batch.size() == batchSize) {
                applied += flush(client, batch, firstLine);
            }
        }
        if (!batch.isEmpty()) {
            applied += flush(client, batch, firstLine);
        }
        return applied;
    }

    private static int flush(OliviaDbClient client, List<JsonNode> batch, int firstLine) {
        int count = batch.size();
        try {
            client.request("POST", "/v1/txn", Map.of("ops", List.copyOf(batch)));
        } catch (OliviaDbException e) {
            throw new IllegalStateException(
                    "fixture lines from " + firstLine + ": " + e.status() + " " + e.getMessage(), e);
        } finally {
            batch.clear();
        }
        return count;
    }
}
