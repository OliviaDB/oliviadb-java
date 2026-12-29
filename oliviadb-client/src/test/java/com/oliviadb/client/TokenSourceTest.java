// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** The rules of a token given as a function, spec {@code sdk-dsl.md} 9. */
class TokenSourceTest {
    private static final long NOW = 1_800_000_000L;
    private static final long SECOND = 1_000_000_000L;

    private final AtomicLong nanos = new AtomicLong();
    private final AtomicInteger asked = new AtomicInteger();

    private static String jwt(long exp) {
        var b = Base64.getUrlEncoder().withoutPadding();
        return b.encodeToString("{}".getBytes(StandardCharsets.UTF_8)) + "."
                + b.encodeToString(("{\"exp\":" + exp + "}").getBytes(StandardCharsets.UTF_8)) + ".s";
    }

    private TokenSource source(Supplier<String> function) {
        return new TokenSource(
                () -> {
                    asked.incrementAndGet();
                    return function.get();
                },
                Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC),
                nanos::get);
    }

    /** Due when a fifth of the lifetime, 30 s at most, is left. */
    private void dueAfter(long lifetime, long seconds) {
        nanos.set(0);
        asked.set(0);
        var source = source(() -> jwt(NOW + lifetime));
        source.get();
        nanos.set(seconds * SECOND - 1);
        source.get();
        assertEquals(1, asked.get());
        nanos.set(seconds * SECOND);
        source.get();
        assertEquals(2, asked.get());
    }

    @Test
    void aTokenIsDueShortlyBeforeItsExpiry() {
        dueAfter(100, 80);
        dueAfter(3600, 3570);
    }

    @Test
    void aTokenWithoutAReadableExpiryOrAlreadyPastItIsKeptUntilA401() {
        for (String token : List.of("opaque", "a.b.c", jwt(NOW - 5))) {
            asked.set(0);
            var source = source(() -> token);
            source.get();
            nanos.addAndGet(1_000_000 * SECOND);
            assertEquals(token, source.get());
            assertEquals(1, asked.get());
            source.rejected(token);
            source.get();
            assertEquals(2, asked.get());
        }
    }

    @Test
    void a401DropsTheTokenItWasSentWithAndNoNewerOne() {
        var next = new AtomicInteger();
        var source = source(() -> "t" + next.incrementAndGet());
        assertEquals("t1", source.get());
        source.rejected("t1");
        assertEquals("t2", source.get());
        source.rejected("t1"); // a late answer to a request that carried the old one
        assertEquals("t2", source.get());
        assertEquals(2, asked.get());
    }

    @Test
    void aFailingFunctionLeavesTheOldTokenInUseAndIsAskedAgainAfterFiveSeconds() {
        var fails = new java.util.concurrent.atomic.AtomicBoolean();
        var source = source(() -> {
            if (fails.get()) {
                throw new IllegalStateException("the identity provider is down");
            }
            return jwt(NOW + 100);
        });
        String first = source.get();
        fails.set(true);
        nanos.set(80 * SECOND);
        assertEquals(first, source.get());
        nanos.addAndGet(5 * SECOND - 1);
        assertEquals(first, source.get());
        assertEquals(2, asked.get());
        nanos.addAndGet(1);
        assertEquals(first, source.get());
        assertEquals(3, asked.get());
        source.rejected(first);
        var error = assertThrows(IllegalStateException.class, source::get);
        assertEquals("the identity provider is down", error.getMessage());
    }

    @Test
    void theThreadsThatWaitShareOneCall() throws Exception {
        var release = new CountDownLatch(1);
        var source = source(() -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "t";
        });
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 8; i++) {
            var t = new Thread(source::get);
            t.start();
            threads.add(t);
        }
        while (threads.stream()
                        .filter(t -> t.getState() == Thread.State.BLOCKED)
                        .count()
                < 7) {
            Thread.onSpinWait();
        }
        release.countDown();
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(1, asked.get());
    }
}
