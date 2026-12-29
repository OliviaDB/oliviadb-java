// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The token a function gives (OliviaDB/oliviadb#1153), kept and shared by the threads that send.
 *
 * <ul>
 *   <li>It is due when a JWT's {@code exp} (read, not checked: the server does that) is near: a fifth of the lifetime
 *       it had when it came, 30 s at most, before it. A token with no {@code exp} that can be read, or already past
 *       it by the local clock, is kept until a 401.
 *   <li>One call at a time: the threads that find it due wait for one refresh.
 *   <li>A 401 drops the token the refused request carried, and only that one.
 *   <li>A function that fails while the token is only due leaves it in use and is asked again 5 s later. Without a
 *       token its exception reaches the caller.
 * </ul>
 */
final class TokenSource {
    private static final long MARGIN = Duration.ofSeconds(30).toNanos();
    private static final long AFTER_FAILURE = Duration.ofSeconds(5).toNanos();

    private record Kept(String token, boolean expires, long refreshAt) {}

    private final Supplier<String> function;
    private final Clock clock;
    private final LongSupplier nanos;
    private volatile Kept kept;

    TokenSource(Supplier<String> function) {
        this(function, Clock.systemUTC(), System::nanoTime);
    }

    TokenSource(Supplier<String> function, Clock clock, LongSupplier nanos) {
        this.function = Objects.requireNonNull(function);
        this.clock = clock;
        this.nanos = nanos;
    }

    private boolean fresh(Kept k) {
        return k != null && (!k.expires() || nanos.getAsLong() - k.refreshAt() < 0);
    }

    /** The token to send now. */
    String get() {
        Kept k = kept;
        if (fresh(k)) {
            return k.token();
        }
        synchronized (this) {
            k = kept;
            if (fresh(k)) {
                return k.token();
            }
            try {
                String token = function.get();
                if (token == null || token.isEmpty()) {
                    throw new IllegalStateException("the token function gave no token");
                }
                kept = keep(token);
                return token;
            } catch (RuntimeException e) {
                if (k == null) {
                    throw e;
                }
                kept = new Kept(k.token(), true, nanos.getAsLong() + AFTER_FAILURE);
                return k.token();
            }
        }
    }

    /** The server refused {@code token} with 401. */
    synchronized void rejected(String token) {
        if (kept != null && kept.token().equals(token)) {
            kept = null;
        }
    }

    private Kept keep(String token) {
        Long exp = expiry(token);
        if (exp != null) {
            long left = exp - clock.instant().getEpochSecond();
            if (left > 0) {
                long lifetime =
                        Duration.ofSeconds(Math.min(left, 100L * 365 * 86400)).toNanos();
                return new Kept(token, true, nanos.getAsLong() + lifetime - Math.min(MARGIN, lifetime / 5));
            }
        }
        return new Kept(token, false, 0);
    }

    /** {@code exp} of a JWT (RFC 7519 4.1.4) in seconds since the epoch, or null when it cannot be read. */
    private static Long expiry(String token) {
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            JsonNode exp = OliviaDbClient.JSON
                    .readTree(Base64.getUrlDecoder().decode(parts[1]))
                    .path("exp");
            return exp.isNumber() ? (Long) exp.longValue() : null;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }
}
