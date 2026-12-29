// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.time.Duration;
import java.util.function.Consumer;

/**
 * The v2 retry controller (design 9.4): the only layer that retries. A transport takes an {@link
 * Attempt} before any I/O and only the controller makes one, so a lower layer cannot send behind its
 * back. The controller counts every send (the first too), keeps one deadline over all attempts and
 * waits, and never sleeps past it. A write whose outcome is unknown is never sent again.
 *
 * @deprecated since 0.7.0: no client call uses it (a v2 call is sent once, a keyed one again under its key); it goes in 0.8
 */
@Deprecated(since = "0.7.0", forRemoval = true)
public final class Retry {
    private Retry() {}

    /**
     * Send budget of one logical call.
     *
     * @param deadline one monotonic deadline over queueing, sends and waits
     * @param maxSends most sends, the first included
     */
    public record Budget(Duration deadline, int maxSends) {
        /** One send, no wait: the default of every v2 call. */
        public static final Budget SINGLE = new Budget(Duration.ZERO, 1);

        /** The explicit opt-in preset for background work: 15 s, at most 5 sends. */
        public static Budget background() {
            return new Budget(Duration.ofSeconds(15), 5);
        }
    }

    /** Whether the logical operation is a retryable read or a side-effecting write. */
    public enum Kind {
        /** A read: a lost read is not a write of unknown outcome. */
        READ,
        /** A write, or anything with an effect. */
        WRITE
    }

    /** Permission to send once. */
    public static final class Attempt {
        private final int number;

        private Attempt(int number) {
            this.number = number;
        }

        /** 1 for the first send. */
        public int number() {
            return number;
        }
    }

    /** Classification of a single send failure passed in {@link AttemptFailed}. */
    public enum Failure {
        /** Nothing was written to the peer. */
        UNSENT,
        /** The server refused and said so (429 or 503 with {@code retryable: true}). */
        REFUSED,
        /** Bytes may have reached the server and no reply came. */
        LOST,
        /** A definite failure, not retried. */
        FAILED
    }

    /** What a transport throws when an attempt fails. */
    public static final class AttemptFailed extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Failure kind;
        private final transient Duration retryAfter;

        /** Creates an attempt-failure wrapper with {@code kind}, underlying {@code cause}, and optional server {@code retryAfter}. */
        public AttemptFailed(Failure kind, Throwable cause, Duration retryAfter) {
            super("attempt failed (" + kind + ")", cause);
            this.kind = kind;
            this.retryAfter = retryAfter;
        }

        /** Returns the failure classification for this attempt. */
        public Failure kind() {
            return kind;
        }
    }

    /** Terminal reason explaining why {@link Retry#run} stopped retrying. */
    public enum Reason {
        /** A write was sent and no answer arrived; its outcome is unknown and it was not retried. */
        OUTCOME_UNKNOWN,
        /** The server returned HTTP 429 rate limiting and the retry budget could not wait. */
        RATE_LIMITED,
        /** The retry budget (deadline or max sends) was exhausted on retryable failures. */
        EXHAUSTED,
        /** A non-retryable failure terminated the call immediately. */
        FAILED
    }

    /** What the controller ends with. */
    public static final class RetryException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Reason reason;
        private final transient Duration retryAfter;

        RetryException(Reason reason, Throwable cause, Duration retryAfter) {
            super(reason + ": " + cause.getMessage(), cause);
            this.reason = reason;
            this.retryAfter = retryAfter;
        }

        /** Returns why the retry loop terminated. */
        public Reason reason() {
            return reason;
        }

        /** Returns the server-advised retry delay, or {@code null} if none was sent. */
        public Duration retryAfter() {
            return retryAfter;
        }
    }

    /** Counters of one logical call. */
    public static final class Stats {
        /** Total number of attempts sent. */
        public int sends;
        /** Number of retries performed after the initial send. */
        public int retries;
        /** Cumulative backoff duration slept between retries. */
        public Duration waited = Duration.ZERO;
    }

    /** Time source and sleeper, so tests do not wait. */
    public interface Clock {
        /** Returns a monotonic timestamp as a {@link Duration}. */
        Duration now();

        /** Sleeps for duration {@code d}. */
        void sleep(Duration d) throws InterruptedException;

        /** Default system clock backed by {@link System#nanoTime()} and {@link Thread#sleep(long)}. */
        Clock SYSTEM = new Clock() {
            @Override
            public Duration now() {
                return Duration.ofNanos(System.nanoTime());
            }

            @Override
            public void sleep(Duration d) throws InterruptedException {
                Thread.sleep(d.toMillis());
            }
        };
    }

    /** One send. */
    @FunctionalInterface
    public interface Send<T> {
        /** Executes one send attempt using permission token {@code a}. */
        T send(Attempt a) throws Exception;
    }

    private static Duration backoff(int afterSend) {
        return Duration.ofMillis(Math.min(50L << Math.min(afterSend - 1, 10), 2000));
    }

    /**
     * Runs {@code f} under {@code budget}. {@code f} spends the {@link Attempt} on exactly one send and
     * throws {@link AttemptFailed} when it fails; any other exception passes through.
     */
    public static <T> T run(Kind kind, Budget budget, Clock clock, Consumer<Duration> observe, Stats stats, Send<T> f)
            throws InterruptedException {
        var start = clock.now();
        while (true) {
            stats.sends++;
            AttemptFailed e;
            try {
                return f.send(new Attempt(stats.sends));
            } catch (AttemptFailed failed) {
                e = failed;
            } catch (RuntimeException | Error other) {
                throw other;
            } catch (Exception other) {
                throw new IllegalStateException(other);
            }
            Throwable cause = e.getCause() == null ? e : e.getCause();
            Duration required = null;
            switch (e.kind) {
                case FAILED -> throw new RetryException(Reason.FAILED, cause, null);
                case LOST -> {
                    if (kind == Kind.WRITE) {
                        throw new RetryException(Reason.OUTCOME_UNKNOWN, cause, null);
                    }
                }
                case REFUSED -> required = e.retryAfter;
                case UNSENT -> {}
                default -> throw new IllegalStateException();
            }
            if (stats.sends >= budget.maxSends()) {
                throw new RetryException(Reason.EXHAUSTED, cause, null);
            }
            var spent = clock.now().minus(start);
            var left = budget.deadline().minus(spent);
            if (left.isNegative()) {
                left = Duration.ZERO;
            }
            var wait = backoff(stats.sends);
            if (required != null && required.compareTo(wait) > 0) {
                wait = required;
            }
            if (wait.compareTo(left) > 0) {
                if (required != null && required.compareTo(left) > 0) {
                    throw new RetryException(Reason.RATE_LIMITED, cause, required);
                }
                throw new RetryException(Reason.EXHAUSTED, cause, null);
            }
            if (observe != null) {
                observe.accept(wait);
            }
            clock.sleep(wait);
            stats.retries++;
            stats.waited = stats.waited.plus(wait);
        }
    }
}
