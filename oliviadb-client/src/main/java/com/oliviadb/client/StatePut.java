// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import org.jspecify.annotations.Nullable;

/**
 * Options for {@link OliviaDbClient#statePut(java.util.List, String, Object, StatePut)}: names
 * {@code ttlMs} and {@code expectedRevision} explicitly so callers cannot swap two adjacent
 * {@code Long} arguments (OliviaDB/oliviadb#942).
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.StatePut;
 * import java.net.URI;
 * import java.time.Duration;
 * import java.util.List;
 * import java.util.Map;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .timeout(Duration.ofSeconds(10))
 *         .retries(2)
 *         .build()) {
 *     client.statePut(List.of("demo"), "k1", Map.of("n", 1), StatePut.expectedRevision(0L).withTtlMs(60_000L));
 *     client.stateList(List.of("demo"), null, 50, true);
 *     client.remember("thread-1", "Customer prefers email", "step-1", List.of("cust:1"), List.of());
 *     client.recall("email preference", 500);
 * }
 * }
 *
 * @param ttlMs optional time-to-live in milliseconds ({@code null}: no expiry)
 * @param expectedRevision optional compare-and-set revision ({@code 0L}: only if absent; {@code null}: unconditional)
 */
public record StatePut(@Nullable Long ttlMs, @Nullable Long expectedRevision) {
    /** No TTL and no compare-and-set check. */
    public static StatePut none() {
        return new StatePut(null, null);
    }

    /** Set only a TTL in milliseconds. */
    public static StatePut ttlMs(long ttlMs) {
        return new StatePut(ttlMs, null);
    }

    /** Set only an expected revision (0: only if absent). */
    public static StatePut expectedRevision(long expectedRevision) {
        return new StatePut(null, expectedRevision);
    }

    /** Return a copy with the given TTL in milliseconds. */
    public StatePut withTtlMs(@Nullable Long ttlMs) {
        return new StatePut(ttlMs, expectedRevision);
    }

    /** Return a copy with the given expected revision. */
    public StatePut withExpectedRevision(@Nullable Long expectedRevision) {
        return new StatePut(ttlMs, expectedRevision);
    }
}
