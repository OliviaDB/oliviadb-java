// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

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
                finish(Async.cause(failure));
                return;
            }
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
