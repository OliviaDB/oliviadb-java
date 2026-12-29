// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.internal.Async;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.function.BiFunction;

/** Demand-driven HTTP catch-up: stop at the first empty batch, never poll while idle. */
final class ChangePages<C> implements Flow.Subscription {
    private final Flow.Subscriber<? super Change<C>> subscriber;
    private final BiFunction<String, Integer, CompletableFuture<Changes<C>>> fetch;
    private final int limit;
    private String position;
    private long demand;
    private boolean subscribed;
    private boolean running;
    private boolean stopped;
    private IllegalArgumentException badDemand;
    private CompletableFuture<?> active;
    /** Failed batches in a row. */
    private int failures;
    /** Asked again after a 401 and nothing delivered since. */
    private boolean renewing;

    ChangePages(
            Flow.Subscriber<? super Change<C>> subscriber,
            String position,
            int limit,
            BiFunction<String, Integer, CompletableFuture<Changes<C>>> fetch) {
        this.subscriber = Objects.requireNonNull(subscriber);
        this.position = position;
        this.limit = limit;
        this.fetch = fetch;
    }

    void subscribe() {
        try {
            subscriber.onSubscribe(this);
        } catch (Throwable subscriberFailure) {
            cancel();
            return;
        }
        synchronized (this) {
            subscribed = true;
            schedule();
        }
    }

    @Override
    public synchronized void request(long n) {
        if (stopped || badDemand != null) {
            return;
        }
        if (n <= 0) {
            badDemand = new IllegalArgumentException("Flow demand must be positive");
            if (active != null) {
                active.cancel(true);
            }
        } else {
            demand = n > Long.MAX_VALUE - demand ? Long.MAX_VALUE : demand + n;
        }
        schedule();
    }

    @Override
    public synchronized void cancel() {
        stopped = true;
        if (active != null) {
            active.cancel(true);
        }
    }

    private void schedule() {
        if (subscribed && !stopped && !running && (demand > 0 || badDemand != null)) {
            running = true;
            CompletableFuture.runAsync(this::nextBatch);
        }
    }

    private void nextBatch() {
        int n;
        String from;
        synchronized (this) {
            if (stopped) {
                return;
            }
            n = badDemand == null ? (int) Math.min(demand, limit) : 0;
            from = position;
        }
        if (n == 0) {
            finish(null);
            return;
        }
        CompletableFuture<Changes<C>> pending;
        try {
            pending = fetch.apply(from, n);
        } catch (RuntimeException e) {
            finish(e);
            return;
        }
        synchronized (this) {
            active = pending;
            if (stopped || badDemand != null) {
                pending.cancel(true);
            }
        }
        pending.whenCompleteAsync((batch, failure) -> {
            if (failure != null) {
                retry(Async.cause(failure), from);
                return;
            }
            failures = 0;
            renewing = false;
            if (batch.changes().isEmpty()) {
                finish(null);
                return;
            }
            if (batch.changes().size() > n
                    || batch.position().isEmpty()
                    || batch.position().equals(from)) {
                finish(new DecodeException("change batch exceeded its limit or did not advance its position"));
                return;
            }
            for (Change<C> change : batch.changes()) {
                synchronized (this) {
                    if (stopped || badDemand != null) {
                        break;
                    }
                    if (demand != Long.MAX_VALUE) {
                        demand--;
                    }
                }
                try {
                    subscriber.onNext(change);
                } catch (Throwable subscriberFailure) {
                    cancel();
                    return;
                }
            }
            synchronized (this) {
                active = null;
                position = batch.position();
                running = false;
                schedule();
            }
        });
    }

    /**
     * Asks for the batch after {@code from} again when the error is one a change stream resumes from
     * (a retryable 503 or a lost connection), five times in a row at most; else ends with it.
     */
    private void retry(Throwable failure, String from) {
        boolean again = failure instanceof OliviaDbException.UnavailableException u
                && (u.retryable() || u instanceof OliviaDbException.ConnectionClosedException);
        if (!renewing && failure instanceof OliviaDbException.AuthenticationException) {
            // The token the batch was asked with ended (OliviaDB/oliviadb#1153): once more.
            renewing = true;
            again = true;
        }
        if (again && failures < 5) {
            failures++;
            CompletableFuture.delayedExecutor(50L << failures, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .execute(() -> {
                        synchronized (this) {
                            active = null;
                            running = false;
                            schedule();
                        }
                    });
            return;
        }
        finish(Db.ChangeStream.named(failure, from));
    }

    private void finish(Throwable failure) {
        synchronized (this) {
            if (stopped) {
                return;
            }
            stopped = true;
            active = null;
            if (badDemand != null) {
                failure = badDemand;
            }
        }
        if (failure == null) {
            subscriber.onComplete();
        } else {
            subscriber.onError(failure);
        }
    }
}
