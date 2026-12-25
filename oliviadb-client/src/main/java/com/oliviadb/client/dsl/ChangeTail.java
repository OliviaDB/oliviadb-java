// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.concurrent.Flow;
import java.util.function.Supplier;

/**
 * The live tail as a {@link Flow.Publisher}: each subscription opens one {@link Db.ChangeStream}
 * and delivers its changes on a thread of its own, as they are requested. The stream is the typed
 * one, so it resumes by itself as {@code stream()} does (spec {@code sdk-dsl.md} 8).
 */
final class ChangeTail<C> implements Flow.Subscription, Runnable {
    private final Flow.Subscriber<? super Change<C>> subscriber;
    private final Supplier<Db.ChangeStream<C>> open;
    private long demand;
    private boolean cancelled;
    private IllegalArgumentException badDemand;
    private Db.ChangeStream<C> stream;

    private ChangeTail(Flow.Subscriber<? super Change<C>> subscriber, Supplier<Db.ChangeStream<C>> open) {
        this.subscriber = subscriber;
        this.open = open;
    }

    static <C> Flow.Publisher<Change<C>> publisher(Supplier<Db.ChangeStream<C>> open) {
        return subscriber -> {
            ChangeTail<C> tail = new ChangeTail<>(java.util.Objects.requireNonNull(subscriber), open);
            try {
                subscriber.onSubscribe(tail);
            } catch (Throwable subscriberFailure) {
                return;
            }
            Thread t = new Thread(tail, "oliviadb-changes");
            t.setDaemon(true);
            t.start();
        };
    }

    @Override
    public synchronized void request(long n) {
        if (n <= 0) {
            badDemand = new IllegalArgumentException("Flow demand must be positive");
            close();
        } else {
            demand = n > Long.MAX_VALUE - demand ? Long.MAX_VALUE : demand + n;
        }
        notifyAll();
    }

    @Override
    public synchronized void cancel() {
        cancelled = true;
        close();
        notifyAll();
    }

    private synchronized void close() {
        if (stream != null) {
            stream.close();
        }
    }

    private synchronized boolean stopped() {
        return cancelled || badDemand != null;
    }

    /** Waits until a change is wanted; false when the subscription has ended. */
    private synchronized boolean wanted() throws InterruptedException {
        while (demand == 0 && !stopped()) {
            wait();
        }
        return !stopped();
    }

    @Override
    public void run() {
        Throwable failure = null;
        try {
            if (!stopped()) {
                Db.ChangeStream<C> opened = open.get();
                synchronized (this) {
                    stream = opened;
                }
                while (wanted() && opened.hasNext() && !stopped()) {
                    Change<C> change = opened.next();
                    synchronized (this) {
                        if (demand != Long.MAX_VALUE) {
                            demand--;
                        }
                    }
                    subscriber.onNext(change);
                }
            }
        } catch (Throwable e) {
            failure = e;
        } finally {
            close();
        }
        synchronized (this) {
            if (cancelled) {
                return;
            }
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
