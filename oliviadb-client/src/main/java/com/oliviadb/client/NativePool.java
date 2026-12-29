// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A small pool of native connections that connects again by itself.
 *
 * <p>Requests are spread over {@code size} connections in turn; a connection that has ended
 * (server restart, failover, network) is replaced by a new one on the next request, so one
 * {@link com.oliviadb.client.dsl.Db} lives across restarts. With several nodes the connector tries
 * them in order, starting with the last one that answered, which is how a client finds the new
 * primary after a failover.
 *
 * <p>What is sent again after a connection ended is decided by what could have happened to the
 * request: one that never left (the connection had ended before) is sent on a new connection, and
 * so is a read that got no answer. A write that was sent and got no answer is never sent again: it
 * fails with {@link OliviaDbException.OutcomeUnknownException}; read the data to find out whether
 * it was applied. A request that fails with a server's answer (conflict, not found, ...) is not
 * sent again.
 *
 * <p><b>Back-off.</b> After a connect that failed, the next one waits first: 50 ms, doubling with
 * each consecutive failure up to 2 s, and the wait is drawn between half of that and all of it
 * (jitter, so that many clients that lost the same server do not return together); a connect that
 * succeeds resets it. {@link #backoff(Duration, Duration)} changes the first wait and the cap.
 * {@link #onReconnect} is told of every connect attempt (slot, attempt, wait, and the failure when
 * there was one) and {@link #onRetry} of every request sent again on a new connection; several
 * hooks may be added to each, and a hook that throws does not stop the others or fail the request.
 *
 * <p>The pool does not keep connections busy: it opens one only when a request needs it. Its
 * default size is 1 (one connection carries many concurrent requests; see {@link NativeClient}).
 *
 * {@snippet :
 * import com.oliviadb.client.NativePool;
 * import java.time.Duration;
 * import java.util.List;
 * try (NativePool pool = NativePool.tcp(List.of("127.0.0.1:7655"), "api-key", "dev-key", 2)
 *         .backoff(Duration.ofMillis(50), Duration.ofSeconds(1))
 *         .retry(Duration.ofSeconds(10), 3)
 *         .timeout(Duration.ofSeconds(5))) {
 *     pool.onReconnect(ev -> System.out.println(ev));
 *     pool.onRetry(ev -> System.out.println(ev.cause()));
 * }
 * }
 */
public final class NativePool implements NativeTransport {
    private final Supplier<NativeClient> connector;
    /** The token function of the pool, null with a credential given as it is. */
    private TokenSource tokens;

    private final AtomicReferenceArray<CompletableFuture<NativeClient>> slots;
    private final AtomicInteger next = new AtomicInteger();
    private volatile boolean closed;
    private volatile long backoffInitialNanos = Duration.ofMillis(50).toNanos();
    private volatile long backoffMaxNanos = Duration.ofSeconds(1).toNanos();
    private volatile long retryForNanos = Duration.ofSeconds(15).toNanos();
    private volatile int retries = 3;
    private volatile Duration requestTimeout;
    private volatile int nodes = 1;
    private volatile java.util.function.IntConsumer advance = node -> {};
    private final List<Consumer<ReconnectEvent>> reconnectHooks = new CopyOnWriteArrayList<>();
    private final List<Consumer<RetryEvent>> retryHooks = new CopyOnWriteArrayList<>();
    /** Consecutive failed connects; 0 after a success. */
    private final AtomicInteger failures = new AtomicInteger();

    /**
     * A request sent again on a new connection because the first one had ended; {@code cause} is
     * what the first try failed with.
     */
    public record RetryEvent(OliviaDbException.UnavailableException cause) {}

    /**
     * The back-off before a connect that follows failed ones: {@code initial} for the second
     * attempt, doubling with each failure, at most {@code max}, drawn between half of that and
     * all of it. Defaults 50 ms and 2 s (the other clients' values).
     */
    public NativePool backoff(Duration initial, Duration max) {
        if (initial.isNegative() || max.compareTo(initial) < 0) {
            throw new IllegalArgumentException("0 <= initial <= max, not " + initial + " and " + max);
        }
        this.backoffInitialNanos = initial.toNanos();
        this.backoffMaxNanos = max.toNanos();
        return this;
    }

    /**
     * Told after every connect attempt, from the thread that made it (OliviaDB/oliviadb#111, #158):
     * a {@link ReconnectEvent}. Several hooks may be added; one that throws does not keep the
     * others from hearing it.
     */
    public NativePool onReconnect(Consumer<ReconnectEvent> hook) {
        reconnectHooks.add(Objects.requireNonNull(hook));
        return this;
    }

    /**
     * Told when a request is sent again on a new connection, before it is (OliviaDB/oliviadb#111):
     * a {@link RetryEvent}. Several hooks may be added; one that throws does not keep the others
     * from hearing it.
     */
    public NativePool onRetry(Consumer<RetryEvent> hook) {
        retryHooks.add(Objects.requireNonNull(hook));
        return this;
    }

    /** The wait before a connect that follows {@code failed} failed ones. */
    /**
     * How long and how often a request that did not reach the server (or a read, or a keyed write,
     * that got no answer) is tried again: until both {@code retryFor} (default 15 s) and
     * {@code retries} rounds over the nodes (default 3) are used up.
     */
    public NativePool retry(Duration retryFor, int retries) {
        if (retryFor.isNegative() || retries < 0) {
            throw new IllegalArgumentException("retryFor and retries are not negative");
        }
        this.retryForNanos = retryFor.toNanos();
        this.retries = retries;
        return this;
    }

    /** The timeout of each request ({@link NativeClient#timeout}), for the connections made from now on. */
    public NativePool timeout(Duration d) {
        this.requestTimeout = d;
        return this;
    }

    private Duration delayAfter(int failed) {
        if (failed == 0) {
            return Duration.ZERO;
        }
        long base = backoffInitialNanos;
        for (int i = 1; i < failed && base < backoffMaxNanos; i++) {
            base = base > Long.MAX_VALUE / 2 ? Long.MAX_VALUE : base * 2;
        }
        base = Math.min(base, backoffMaxNanos);
        long half = base / 2;
        return Duration.ofNanos(
                half + (base - half > 0 ? ThreadLocalRandom.current().nextLong(base - half + 1) : 0));
    }

    private static <E> void tell(List<Consumer<E>> hooks, E event) {
        for (Consumer<E> hook : hooks) {
            try {
                hook.accept(event);
            } catch (RuntimeException ignored) {
                // a hook cannot fail a request
            }
        }
    }

    @SuppressWarnings("unchecked")
    private NativePool(Supplier<NativeClient> connector, int size) {
        if (size < 1) {
            throw new IllegalArgumentException("a pool needs at least one connection, not " + size);
        }
        this.connector = connector;
        this.slots = new AtomicReferenceArray<>(size);
    }

    /**
     * A pool of {@code size} connections made by {@code connector}, which is called whenever a
     * connection is needed (it may throw {@link UncheckedIOException} or {@link OliviaDbException}
     * when its server is not there).
     */
    public static NativePool of(Supplier<NativeClient> connector, int size) {
        return new NativePool(connector, size);
    }

    /**
     * A pool over plain TCP to {@code nodes} ({@code host:port} each, tried in order, the last one
     * that answered first).
     */
    public static NativePool tcp(List<String> nodes, String scheme, String credential, int size) {
        return tcp(nodes, scheme, credential, size, NativeClient.CONNECT_TIMEOUT);
    }

    /**
     * As {@link #tcp(List, String, String, int)}; {@code connectTimeout} bounds the connect and the
     * handshake of each node, after which the pool goes on to the next node.
     */
    public static NativePool tcp(
            List<String> nodes, String scheme, String credential, int size, java.time.Duration connectTimeout) {
        return ofNodes(
                nodes, hp -> NativeClient.connectTcp(host(hp), port(hp), scheme, credential, connectTimeout), size);
    }

    /** As {@link #tcp}, over TLS ({@link NativeClient#connectTls(String, int, NativeClient.TlsOptions, String, String)}). */
    public static NativePool tls(
            List<String> nodes, NativeClient.TlsOptions tls, String scheme, String credential, int size) {
        return tls(nodes, tls, scheme, credential, size, NativeClient.CONNECT_TIMEOUT);
    }

    /** As {@link #tls(List, NativeClient.TlsOptions, String, String, int)} with a connect and handshake timeout per node. */
    public static NativePool tls(
            List<String> nodes,
            NativeClient.TlsOptions tls,
            String scheme,
            String credential,
            int size,
            java.time.Duration connectTimeout) {
        try {
            // A CA file that is not there is a configuration error: said now, and read again at each connect.
            tls.factory();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalArgumentException("TLS: " + e.getMessage(), e);
        } catch (java.io.IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
        return ofNodes(
                nodes,
                hp -> NativeClient.connectTls(host(hp), port(hp), tls, scheme, credential, connectTimeout),
                size);
    }

    /**
     * As {@link #tcp(List, String, String, int)} with the function that gives the token (OliviaDB/oliviadb#1153). The
     * token is kept and shared by the connections; shortly before a JWT's {@code exp} the pool opens new ones and
     * leaves the old to the requests and streams in flight; a request refused with 401 is sent once more on a new
     * connection when the function gives another token.
     */
    public static NativePool tcp(List<String> nodes, String scheme, Supplier<String> credential, int size) {
        TokenSource source = new TokenSource(credential);
        return ofNodes(
                        nodes,
                        hp -> renewing(
                                source,
                                t -> NativeClient.connectTcp(
                                        host(hp), port(hp), scheme, t, NativeClient.CONNECT_TIMEOUT)),
                        size)
                .with(source);
    }

    /** As {@link #tcp(List, String, Supplier, int)}, over TLS. */
    public static NativePool tls(
            List<String> nodes, NativeClient.TlsOptions tls, String scheme, Supplier<String> credential, int size) {
        try {
            tls.factory();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalArgumentException("TLS: " + e.getMessage(), e);
        } catch (java.io.IOException e) {
            throw new UncheckedIOException(e.getMessage(), e);
        }
        TokenSource source = new TokenSource(credential);
        return ofNodes(
                        nodes,
                        hp -> renewing(
                                source,
                                t -> NativeClient.connectTls(
                                        host(hp), port(hp), tls, scheme, t, NativeClient.CONNECT_TIMEOUT)),
                        size)
                .with(source);
    }

    private NativePool with(TokenSource source) {
        this.tokens = source;
        return this;
    }

    /** A connection with the token; refused with 401, once more with another one when the function gives it. */
    private static NativeClient renewing(TokenSource source, Function<String, NativeClient> connect) {
        String token = source.get();
        try {
            return connect.apply(token);
        } catch (OliviaDbException.AuthenticationException refused) {
            source.rejected(token);
            String fresh = source.get();
            if (fresh.equals(token)) {
                throw refused;
            }
            return connect.apply(fresh);
        }
    }

    /** Whether {@code c} holds a token that is no longer the one to send. */
    private boolean outdated(NativeClient c) {
        return tokens != null && !tokens.get().equals(c.credential);
    }

    private static String host(String hp) {
        int i = hp.lastIndexOf(':');
        return i < 0 ? hp : hp.substring(0, i);
    }

    private static int port(String hp) {
        int i = hp.lastIndexOf(':');
        if (i < 0) {
            throw new IllegalArgumentException("a node is host:port, not " + hp);
        }
        return Integer.parseInt(hp.substring(i + 1));
    }

    /** A connector that tries the nodes in order, starting with the one that worked last. */
    private static NativePool ofNodes(List<String> nodes, Function<String, NativeClient> connect, int size) {
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("no nodes");
        }
        List<String> ns = List.copyOf(nodes);
        AtomicInteger good = new AtomicInteger();
        Supplier<NativeClient> inOrder = () -> {
            RuntimeException last = null;
            RuntimeException settled = null; // spec 2.1: stays the answer after one pass
            int start = good.get();
            for (int k = 0; k < ns.size(); k++) {
                int i = Math.floorMod(start + k, ns.size());
                try {
                    NativeClient c = connect.apply(ns.get(i));
                    c.node = i;
                    good.set(i);
                    return c;
                } catch (UncheckedIOException | OliviaDbException e) {
                    last = e;
                    if (e instanceof OliviaDbException x && !x.retryable()) {
                        settled = e;
                    }
                }
            }
            throw settled != null ? settled : last;
        };
        var pool = new NativePool(inOrder, size);
        pool.nodes = ns.size();
        pool.advance = node -> good.set((node + 1) % ns.size());
        return pool;
    }

    private static final long REFUSAL_GRACE_MS = 100;

    /**
     * The connection of slot {@code i}: the open one, or a new one in its place. The slot's lock is
     * held only to look and to install, never while connecting: a node that accepts and stays
     * silent holds up the threads that wait for this connection (they share one connect), not
     * those of the other slots, and not the pool's close.
     */
    private NativeClient connection(int i) {
        while (!closed) {
            CompletableFuture<NativeClient> existing = slots.get(i);
            if (existing != null && !existing.isCompletedExceptionally()) {
                NativeClient current = awaitConnection(existing);
                if (!current.isClosed() && !outdated(current)) {
                    return current;
                }
            }
            CompletableFuture<NativeClient> attempt = new CompletableFuture<>();
            if (slots.compareAndSet(i, existing, attempt)) {
                retire(existing);
                connect(attempt, i);
                return awaitConnection(attempt);
            }
        }
        throw poolClosed();
    }

    private CompletableFuture<NativeClient> connectionAsync(int i) {
        while (!closed) {
            var existing = slots.get(i);
            if (existing != null && !existing.isCompletedExceptionally()) {
                try {
                    NativeClient current = existing.getNow(null);
                    if (current == null || !current.isClosed() && !outdated(current)) {
                        return existing;
                    }
                } catch (CompletionException racedFailure) {
                    return existing;
                }
            }
            var attempt = new CompletableFuture<NativeClient>();
            if (slots.compareAndSet(i, existing, attempt)) {
                retire(existing);
                com.oliviadb.client.internal.Async.SOCKET_IO.execute(() -> connect(attempt, i));
                return attempt;
            }
        }
        return CompletableFuture.failedFuture(poolClosed());
    }

    /** A replaced connection is closed once the requests and streams on it have ended. */
    private static void retire(CompletableFuture<NativeClient> replaced) {
        NativeClient old = connected(replaced);
        if (old != null) {
            old.closeWhenIdle();
        }
    }

    private static OliviaDbException poolClosed() {
        return OliviaDbException.unavailableClosed("the pool is closed", null);
    }

    private void connect(CompletableFuture<NativeClient> attempt, int slot) {
        try {
            if (closed) {
                throw poolClosed();
            }
            int failed = failures.get();
            Duration delay = delayAfter(failed);
            if (!delay.isZero()) {
                try {
                    java.util.concurrent.TimeUnit.NANOSECONDS.sleep(delay.toNanos());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw OliviaDbException.unavailable("interrupted while waiting to connect again", e);
                }
                if (closed) {
                    throw poolClosed();
                }
            }
            NativeClient client;
            try {
                client = Objects.requireNonNull(connector.get(), "connector returned no connection");
                if (requestTimeout != null) {
                    client.timeout(requestTimeout);
                }
            } catch (RuntimeException e) {
                if (!closed) {
                    failures.incrementAndGet();
                    if (!reconnectHooks.isEmpty()) {
                        tell(reconnectHooks, new ReconnectEvent(slot, failed + 1, delay, e));
                    }
                }
                throw e;
            }
            if (closed) {
                client.close();
                attempt.completeExceptionally(poolClosed());
                return;
            }
            failures.set(0);
            if (!reconnectHooks.isEmpty()) {
                tell(reconnectHooks, new ReconnectEvent(slot, failed + 1, delay, null));
            }
            if (!attempt.complete(client)) {
                client.close();
                attempt.completeExceptionally(poolClosed());
            }
        } catch (UncheckedIOException e) {
            attempt.completeExceptionally(OliviaDbException.unavailable("no connection: " + e.getMessage(), e));
        } catch (OliviaDbException.UnavailableException e) {
            Throwable io = e.getCause();
            attempt.completeExceptionally(
                    io == null || !e.retryable()
                            ? e
                            : OliviaDbException.unavailable(
                                    "no connection: "
                                            + e.problem().path("detail").asText(),
                                    io));
        } catch (RuntimeException | Error e) {
            attempt.completeExceptionally(e);
        }
    }

    private static NativeClient awaitConnection(CompletableFuture<NativeClient> connection) {
        try {
            return connection.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    private static NativeClient connected(CompletableFuture<NativeClient> connection) {
        try {
            return connection == null ? null : connection.getNow(null);
        } catch (CompletionException e) {
            return null;
        }
    }

    /** One request, sent again once on a new connection when the failure says it could not have been applied. */
    private <T> T call(Function<NativeClient, T> request) {
        return call(request, false);
    }

    /** One call with its retries; {@code keyed}: a write under an idempotency key. */
    private <T> T call(Function<NativeClient, T> request, boolean keyed) {
        var tries = new Tries(keyed);
        int i = Math.floorMod(next.getAndIncrement(), slots.length());
        while (true) {
            NativeClient c = null;
            try {
                c = connection(i);
                return request.apply(c);
            } catch (OliviaDbException e) {
                long delay = tries.failed(e, c, i);
                try {
                    TimeUnit.MILLISECONDS.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private <T> CompletableFuture<T> callAsync(Function<NativeClient, CompletableFuture<T>> request) {
        return callAsync(request, false);
    }

    private <T> CompletableFuture<T> callAsync(Function<NativeClient, CompletableFuture<T>> request, boolean keyed) {
        var result = new CompletableFuture<T>();
        int i = Math.floorMod(next.getAndIncrement(), slots.length());
        callAsync(result, i, request, new Tries(keyed));
        return result;
    }

    private <T> void callAsync(
            CompletableFuture<T> result, int i, Function<NativeClient, CompletableFuture<T>> request, Tries tries) {
        connectionAsync(i).whenCompleteAsync((client, connectFailure) -> {
            if (result.isDone()) {
                return;
            }
            if (connectFailure != null) {
                again(result, i, request, tries, null, com.oliviadb.client.internal.Async.cause(connectFailure));
                return;
            }
            try {
                var active = request.apply(client);
                com.oliviadb.client.internal.Async.track(result, active);
                active.whenComplete((v, failure) -> {
                    if (result.isDone()) {
                        return;
                    }
                    if (failure != null) {
                        again(result, i, request, tries, client, com.oliviadb.client.internal.Async.cause(failure));
                    } else {
                        result.complete(v);
                    }
                });
            } catch (RuntimeException e) {
                again(result, i, request, tries, client, e);
            }
        });
    }

    private <T> void again(
            CompletableFuture<T> result,
            int i,
            Function<NativeClient, CompletableFuture<T>> request,
            Tries tries,
            NativeClient client,
            Throwable failure) {
        if (!(failure instanceof OliviaDbException e)) {
            result.completeExceptionally(failure);
            return;
        }
        // Off the connection's reader thread: what follows may wait.
        com.oliviadb.client.internal.Async.SOCKET_IO.execute(() -> {
            try {
                long delay = tries.failed(e, client, i);
                CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS)
                        .execute(() -> callAsync(result, i, request, tries));
            } catch (RuntimeException last) {
                result.completeExceptionally(last);
            }
        });
    }

    /** The retries of one call. */
    private final class Tries {
        private final boolean keyed;
        private final long deadline = System.nanoTime() + retryForNanos;
        private int attempt;
        /** The call was sent once more with a new token after a 401. */
        private boolean renewed;
        /**
         * A keyed write whose answer was lost or 504 outcome-unknown: what the call ends with if no
         * later attempt is answered.
         */
        private OliviaDbException.OutcomeUnknownException unknown;

        Tries(boolean keyed) {
            this.keyed = keyed;
        }

        private static OliviaDbException.OutcomeUnknownException stillUnknown(
                OliviaDbException.OutcomeUnknownException first, OliviaDbException then) {
            if (then instanceof OliviaDbException.OutcomeUnknownException u) {
                return u;
            }
            if (then == null) {
                return first;
            }
            String head = first.detail() == null || first.detail().isEmpty() ? first.getMessage() : first.detail();
            String tail = then.detail() == null || then.detail().isEmpty() ? then.getMessage() : then.detail();
            if (tail.equals(head)) {
                return first;
            }
            var p = first.problem().isObject()
                    ? ((com.fasterxml.jackson.databind.node.ObjectNode) first.problem()).deepCopy()
                    : com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            p.put("type", "outcome-unknown")
                    .put("detail", head + "; then " + tail)
                    .put("retryable", false);
            return (OliviaDbException.OutcomeUnknownException) OliviaDbException.of(504, p);
        }

        /** The pause before the next attempt; throws what the call ends with when there is none. */
        long failed(OliviaDbException e, NativeClient c, int slot) {
            // A 401 is answered before any work, a write's too; the server closes the connection (OliviaDB#1153).
            if (tokens != null && c != null && e instanceof OliviaDbException.AuthenticationException && !closed) {
                tokens.rejected(c.credential);
                if (!renewed) {
                    boolean another = false;
                    try {
                        another = !tokens.get().equals(c.credential);
                    } catch (RuntimeException ignored) {
                        // the function gives no token: the 401 is the answer
                    }
                    if (another) {
                        renewed = true;
                        var held = slots.get(slot);
                        if (held != null && connected(held) == c && slots.compareAndSet(slot, held, null)) {
                            c.closeWhenIdle();
                        }
                        return 0;
                    }
                }
                throw unknown != null ? stillUnknown(unknown, e) : e;
            }
            boolean lost = keyed && e instanceof OliviaDbException.OutcomeUnknownException;
            // A connection that ended takes a new one; a refusal is sent again only where the server
            // marked it retryable.
            boolean refused = (e instanceof OliviaDbException.UnavailableException
                            || e instanceof OliviaDbException.RateLimitedException)
                    && (e.retryable() || e instanceof OliviaDbException.ConnectionClosedException);
            if (!(lost || refused) || closed) {
                boolean unsettled = e instanceof OliviaDbException.UnavailableException
                        || e instanceof OliviaDbException.RateLimitedException
                        || e instanceof OliviaDbException.AuthenticationException
                        || e.retryable();
                throw unknown != null && unsettled ? stillUnknown(unknown, e) : e;
            }
            if (lost && unknown == null) {
                unknown = (OliviaDbException.OutcomeUnknownException) e;
            }
            attempt++;
            if (attempt > retries * nodes && System.nanoTime() - deadline >= 0) {
                throw unknown != null ? stillUnknown(unknown, e) : e;
            }
            if (!retryHooks.isEmpty() && e instanceof OliviaDbException.UnavailableException u) {
                tell(retryHooks, new RetryEvent(u));
            }
            if (c != null) {
                if (e instanceof OliviaDbException.UnavailableException u && u.answered()) {
                    // The server may close the connection right after its refusal and the reader may
                    // not have seen that yet: sending the request again on it would be lost with the
                    // connection (outcome unknown). Give the end a moment to show.
                    c.awaitClosed(REFUSAL_GRACE_MS);
                }
                if (nodes > 1) {
                    leave(slot, c);
                }
            }
            return attempt % nodes == 0 ? Math.min(1000L, 200L * attempt) : 0;
        }
    }

    /** Takes a connection to a node that refuses or says nothing out of the pool: the next node's turn. */
    private void leave(int slot, NativeClient c) {
        var held = slots.get(slot);
        advance.accept(c.node);
        if (held != null && connected(held) == c && slots.compareAndSet(slot, held, null)) {
            c.closeWhenIdle();
        }
    }

    private static boolean keyed(JsonNode body) {
        return body != null && !body.path("idempotency_key").asText("").isEmpty();
    }

    @Override
    public CompletableFuture<NativeClient.Rows> getAsync(String path, Map<String, String> params) {
        Map<String, String> query = Map.copyOf(params);
        return callAsync(c -> c.getAsync(path, query));
    }

    @Override
    public CompletableFuture<NativeClient.Rows> lookupAsync(String index, Map<String, String> params) {
        Map<String, String> query = Map.copyOf(params);
        return callAsync(c -> c.lookupAsync(index, query));
    }

    @Override
    public CompletableFuture<NativeClient.Rows> searchAsync(String aggregate, JsonNode body) {
        JsonNode snapshot = body.deepCopy();
        return callAsync(c -> c.searchAsync(aggregate, snapshot));
    }

    @Override
    public CompletableFuture<NativeClient.Ack> txnAsync(JsonNode body) {
        JsonNode snapshot = body == null ? null : body.deepCopy();
        return callAsync(c -> c.txnAsync(snapshot), keyed(snapshot));
    }

    @Override
    public NativeClient.Rows get(String path, Map<String, String> params) {
        return call(c -> c.get(path, params));
    }

    @Override
    public NativeClient.Rows lookup(String index, Map<String, String> params) {
        return call(c -> c.lookup(index, params));
    }

    @Override
    public NativeClient.Rows search(String aggregate, JsonNode body) {
        return call(c -> c.search(aggregate, body));
    }

    @Override
    public NativeClient.Ack write(String method, String path, JsonNode body) {
        return call(c -> c.write(method, path, body));
    }

    @Override
    public NativeClient.Ack write(String method, String path, JsonNode body, String key) {
        return call(c -> c.write(method, path, body, key), key != null && !key.isEmpty());
    }

    @Override
    public NativeClient.Ack writeHandled(String method, String path, JsonNode body, String txnId) {
        return call(c -> c.writeHandled(method, path, body, txnId));
    }

    /** As {@link NativeClient#outcome}. */
    public JsonNode outcome(String txnId) {
        return call(c -> c.outcome(txnId));
    }

    @Override
    public JsonNode count(boolean lookup, String path, Map<String, String> params) {
        return call(c -> c.count(lookup, path, params));
    }

    @Override
    public NativeClient.Ack find(String type, List<String> by, List<String> key, Map<String, String> params) {
        return call(c -> c.find(type, by, key, params));
    }

    @Override
    public CompletableFuture<NativeClient.Ack> findAsync(
            String type, List<String> by, List<String> key, Map<String, String> params) {
        List<String> b = List.copyOf(by);
        List<String> k = List.copyOf(key);
        Map<String, String> query = Map.copyOf(params);
        return callAsync(c -> c.findAsync(type, b, k, query));
    }

    @Override
    public NativeClient.Ack layoutGet(String id) {
        return call(c -> c.layoutGet(id));
    }

    @Override
    public NativeClient.Ack catalog() {
        return call(NativeClient::catalog);
    }

    @Override
    public NativeClient.Ack batchGet(JsonNode body) {
        return call(c -> c.batchGet(body));
    }

    @Override
    public NativeClient.Ack vectorSearch(String index, JsonNode body) {
        return call(c -> c.vectorSearch(index, body));
    }

    @Override
    public NativeClient.Ack txn(JsonNode body) {
        return call(c -> c.txn(body), keyed(body));
    }

    @Override
    public List<String[]> layoutFields(String layout) {
        for (int i = 0; i < slots.length(); i++) {
            NativeClient c = connected(slots.get(i));
            List<String[]> f = c == null ? null : c.layoutFields(layout);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    @Override
    public <T> java.util.concurrent.Flow.Publisher<T> changesPublisher(
            List<String> paths, String from, int capacity, Function<NativeClient.Change, T> decode) {
        return NativeClient.watchPublisher(
                paths,
                from,
                capacity,
                decode,
                () -> connectionAsync(Math.floorMod(next.getAndIncrement(), slots.length())));
    }

    /** The stream runs on one connection; a pool does not resume it on another after a restart. */
    @Override
    public NativeClient.Changes changes(List<String> paths, String from) {
        return call(c -> c.changes(paths, from));
    }

    @Override
    public NativeClient.Changes changes(List<String> paths, String from, int buffer) {
        return call(c -> c.changes(paths, from, buffer));
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    /** Ensure an authenticated connection is open, without requiring permission for a data request. */
    public void connect() {
        connection(0);
    }

    /** The number of connections open now (for tests and health checks). */
    public int open() {
        int n = 0;
        for (int i = 0; i < slots.length(); i++) {
            NativeClient c = connected(slots.get(i));
            if (c != null && !c.isClosed()) {
                n++;
            }
        }
        return n;
    }

    @Override
    public void close() {
        closed = true;
        for (int i = 0; i < slots.length(); i++) {
            CompletableFuture<NativeClient> connection = slots.getAndSet(i, null);
            if (connection != null && !connection.completeExceptionally(poolClosed())) {
                NativeClient client = connected(connection);
                if (client != null) {
                    client.close();
                }
            }
        }
    }
}
