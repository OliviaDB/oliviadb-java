// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.internal;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Internal composition helpers. Cancellation of a derived future follows the active exchange.
 *
 * @hidden
 */
public final class Async {
    private Async() {}

    // Socket connect and write can block, but no task waits here for a reply.
    public static final ExecutorService SOCKET_IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "oliviadb-socket-io");
        t.setDaemon(true);
        return t;
    });

    /** A single writer drain per connection, scheduled only while it has work. */
    public static java.util.concurrent.Executor socketWriter() {
        var queue = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var draining = new java.util.concurrent.atomic.AtomicBoolean();
        return new java.util.concurrent.Executor() {
            @Override
            public void execute(Runnable task) {
                queue.add(task);
                start();
            }

            private void start() {
                if (draining.compareAndSet(false, true)) {
                    SOCKET_IO.execute(this::drain);
                }
            }

            private void drain() {
                try {
                    Runnable work;
                    while ((work = queue.poll()) != null) {
                        work.run();
                    }
                } finally {
                    draining.set(false);
                    if (!queue.isEmpty()) {
                        start();
                    }
                }
            }
        };
    }

    public static Throwable cause(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

    public static boolean stopped(Throwable failure) {
        return cause(failure) instanceof CancellationException || cause(failure) instanceof TimeoutException;
    }

    public static void track(CompletableFuture<?> result, CompletableFuture<?> active) {
        result.whenComplete((v, failure) -> {
            if (stopped(failure) && !active.isDone()) {
                active.cancel(true);
            }
        });
    }

    public static <T> void copy(CompletableFuture<T> result, CompletableFuture<T> active) {
        track(result, active);
        active.whenComplete((value, failure) -> {
            if (failure == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(cause(failure));
            }
        });
    }

    public static <T, R> CompletableFuture<R> map(CompletableFuture<T> source, Function<T, R> mapper) {
        var result = source.thenApply(mapper);
        track(result, source);
        return result;
    }

    public static <T, R> CompletableFuture<R> compose(
            CompletableFuture<T> source, Function<T, CompletableFuture<R>> mapper) {
        var result = new CompletableFuture<R>();
        track(result, source);
        source.whenComplete((v, failure) -> {
            if (result.isDone()) {
                return;
            }
            if (failure != null) {
                result.completeExceptionally(cause(failure));
            } else {
                try {
                    copy(result, mapper.apply(v));
                } catch (RuntimeException e) {
                    result.completeExceptionally(e);
                }
            }
        });
        return result;
    }

    public static <T> T await(CompletableFuture<T> f) {
        try {
            return f.get();
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            Throwable failure = cause(e);
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new CompletionException(failure);
        }
    }
}
