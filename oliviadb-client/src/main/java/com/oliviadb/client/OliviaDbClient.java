// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.internal.Async;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;

/**
 * Client for OliviaDB's network API (spec/oliviadb-api.openapi.json): agent memory and layer-1
 * reads over HTTPS, on {@link java.net.http.HttpClient} (JDK 17+).
 *
 * <pre>{@code
 * OliviaDbClient oliviadb = OliviaDbClient.builder(URI.create("https://oliviadb.example:8443")).token(accessToken).build();
 * oliviadb.remember("t1", "Ann works at Acme.", "s1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
 * RecallResult r = oliviadb.recall("Where does Ann work?", 500);
 * }</pre>
 *
 * Arguments and results are those of the MCP tools of the same name; failures throw
 * {@link OliviaDbException}, retried when the server marks them retryable.
 *
 * <h2>Threads and lifecycle</h2>
 *
 * <p><b>Thread-safe.</b> Build one client per process (per installation) and share it across
 * threads, for instance as a singleton bean: it is immutable after {@link Builder#build()}, and its
 * {@link java.net.http.HttpClient} keeps and reuses connections for all of them. Do not build one
 * per request and do not pool clients. Calls block the calling thread (virtual threads are fine).
 *
 * <p><b>Lifecycle.</b> Nothing to open: connections are made when needed, so the next request
 * after a server restart connects again; with several nodes a refused connection or a retryable
 * 503 moves the client to the node the answer names as primary (failover). A process keeps one
 * client and never closes it; a test or tool that builds clients for short-lived servers closes
 * each ({@link #close}, or try-with-resources) to release the selector thread and the pooled
 * connections of its {@link java.net.http.HttpClient}.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.StatePut;
 * import java.net.URI;
 * import java.util.List;
 * import java.util.Map;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     client.statePut(List.of("demo"), "k1", Map.of("n", 1), StatePut.none());
 *     var doc = client.stateGet(List.of("demo"), "k1");
 *     System.out.println(doc);
 * }
 * }
 */
public final class OliviaDbClient implements AutoCloseable, JsonTransport {
    private final java.util.List<URI> bases;
    private volatile int cur;
    /** The {@code Authorization} header of a key or a token given as it is; null with a {@link #tokens function}. */
    private final String auth;

    private final TokenSource tokens;
    /** Replaced when a node does not serve: {@link #leave}. */
    private volatile HttpClient http;

    private volatile Slot httpSlot;

    private final HttpClient.Builder httpBuilder;
    /** Active and draining clients, for {@link #close}; retired clients remove themselves on shutdown. */
    private final java.util.Set<Slot> made = new java.util.HashSet<>();

    /**
     * Tracks in-flight requests of one {@link HttpClient} so a replaced client shuts down as soon as
     * its last request finishes instead of waiting for garbage collection (OliviaDB/oliviadb#1010).
     */
    private final class Slot {
        final HttpClient client;
        private int inFlight;
        private boolean retired;
        private boolean shutDown;

        Slot(HttpClient client) {
            this.client = client;
        }

        synchronized boolean acquire() {
            if (retired) {
                return false;
            }
            inFlight++;
            return true;
        }

        void release() {
            boolean closeNow;
            synchronized (this) {
                inFlight--;
                closeNow = retired && inFlight == 0 && !shutDown;
                if (closeNow) {
                    shutDown = true;
                }
            }
            if (closeNow) {
                shutdownSlot(this);
            }
        }

        void retire() {
            boolean closeNow;
            synchronized (this) {
                if (retired) {
                    return;
                }
                retired = true;
                closeNow = inFlight == 0 && !shutDown;
                if (closeNow) {
                    shutDown = true;
                }
            }
            if (closeNow) {
                shutdownSlot(this);
            }
        }

        void closeNow() {
            boolean doClose;
            synchronized (this) {
                retired = true;
                doClose = !shutDown;
                shutDown = true;
            }
            if (doClose) {
                shutdownSlot(this);
            }
        }
    }

    private Slot acquireSlot() {
        while (true) {
            if (closed) {
                throw new IllegalStateException("the client is closed");
            }
            Slot s = httpSlot;
            if (s.acquire()) {
                return s;
            }
        }
    }

    private void shutdownSlot(Slot slot) {
        synchronized (made) {
            made.remove(slot);
        }
        try {
            HttpClient.class.getMethod("shutdownNow").invoke(slot.client);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // JDK 17 to 20: no HttpClient.shutdownNow; nothing to release by hand
        }
    }

    private final int retries;
    private final Duration retryFor;
    private final java.util.function.Supplier<String> traceparent;
    private final java.util.List<java.util.function.Consumer<RetryEvent>> retryHooks;
    private final Duration timeout;
    static final ObjectMapper JSON = new ObjectMapper();

    /** The default of {@link Builder#retryFor(Duration)}: longer than a failover takes (5.7 s measured). */
    public static final Duration DEFAULT_RETRY_FOR = Duration.ofSeconds(15);

    private OliviaDbClient(Builder b) {
        this.bases = b.bases.stream()
                .map(u -> URI.create(u.toString().replaceAll("/+$", "")))
                .toList();
        this.tokens = b.tokenSupplier == null ? null : new TokenSource(b.tokenSupplier);
        this.auth = tokens != null ? null : b.token != null ? "Bearer " + b.token : "Token " + b.apiKey;
        for (URI u : bases) {
            if ("http".equalsIgnoreCase(u.getScheme()) && u.getHost() != null) {
                ClearText.warn(u.getHost());
            }
        }
        HttpClient.Builder hb = HttpClient.newBuilder().connectTimeout(b.timeout);
        if (b.ssl != null) {
            hb.sslContext(b.ssl);
        }
        this.httpBuilder = hb;
        this.httpSlot = new Slot(hb.build());
        this.http = httpSlot.client;
        made.add(httpSlot);
        this.retries = b.retries;
        this.retryFor = b.retryFor;
        this.traceparent = b.traceparent;
        this.retryHooks = java.util.List.copyOf(b.retryHooks);
        this.timeout = b.timeout;
    }

    private volatile boolean closed;

    /**
     * Releases the connections and threads of the underlying {@link java.net.http.HttpClient}:
     * requests in flight fail and later ones throw {@link IllegalStateException}. On JDK 21 and later
     * this calls {@code HttpClient.shutdownNow()}; on older JDKs, whose client has no such method,
     * it only marks this client closed (the client's resources are freed when it is garbage
     * collected). Closing twice is harmless.
     */
    @Override
    public void close() {
        List<Slot> all;
        synchronized (made) {
            closed = true;
            all = new ArrayList<>(made);
            made.clear();
        }
        for (Slot s : all) {
            s.closeNow();
        }
    }

    /**
     * Drops the connections of {@code used} when its node does not serve at all (a standby, or one
     * shutting down): behind one address for several nodes a kept connection stays with the node that
     * refused. {@link HttpClient} has no call to close one connection, so the next request gets a new
     * client and {@code used} shuts down as soon as its in-flight requests finish.
     */
    private void leave(Slot used, OliviaDbException refused) {
        String kind = refused.problem().path("type").asText("");
        kind = kind.substring(kind.lastIndexOf('/') + 1);
        if (refused.status() != 503
                || !refused.retryable()
                || !("unavailable".equals(kind) || "shutting-down".equals(kind))) {
            return;
        }
        boolean retire = false;
        synchronized (made) {
            if (!closed && httpSlot == used) {
                httpSlot = new Slot(httpBuilder.build());
                http = httpSlot.client;
                made.add(httpSlot);
                retire = true;
            }
        }
        if (retire) {
            used.retire();
        }
    }

    /** Starts building an {@link OliviaDbClient} targeting a single server base URI. */
    public static Builder builder(URI base) {
        return new Builder(java.util.List.of(base));
    }

    /**
     * Every node of a high-availability pair: a refused connection or a retryable 503 moves
     * the client to the node the answer names as primary ({@code oliviadb-primary}), else to the
     * next one.
     */
    public static Builder builder(java.util.List<URI> nodes) {
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("no base URL");
        }
        return new Builder(nodes);
    }

    /** Builder for configuring authentication, TLS, HA nodes, retries, timeouts, and tracing on {@link OliviaDbClient}. */
    public static final class Builder {
        private final java.util.List<URI> bases;
        private String token;
        private String apiKey;
        private java.util.function.Supplier<String> tokenSupplier;
        private SSLContext ssl;
        private java.nio.file.Path caFile;
        private String serverName;
        private int retries = 3;
        private Duration retryFor = DEFAULT_RETRY_FOR;
        private java.util.function.Supplier<String> traceparent;
        private final java.util.List<java.util.function.Consumer<RetryEvent>> retryHooks = new java.util.ArrayList<>();
        private Duration timeout = Duration.ofSeconds(30);

        private Builder(java.util.List<URI> bases) {
            this.bases = new java.util.ArrayList<>(java.util.List.copyOf(Objects.requireNonNull(bases)));
        }

        /**
         * A further node of a high-availability pair, as one more entry of {@link OliviaDbClient#builder(java.util.List)}.
         */
        public Builder node(URI further) {
            bases.add(Objects.requireNonNull(further));
            return this;
        }

        /** Sets a static OAuth / JWT bearer token ({@code Authorization: Bearer}). */
        public Builder token(String t) {
            this.token = t;
            return this;
        }

        /**
         * The function that gives the access token (OliviaDB/oliviadb#1153). The token is kept, and the function is
         * asked again shortly before a JWT's {@code exp} and after a 401, one call for all the threads that wait; a
         * request refused with 401 is sent once more when the function now gives another token, a write too.
         */
        public Builder tokenSupplier(java.util.function.Supplier<String> source) {
            this.tokenSupplier = source;
            return this;
        }

        /** Sets a static API key ({@code Authorization: Token}). */
        public Builder apiKey(String k) {
            this.apiKey = k;
            return this;
        }

        /** Configures a custom TLS {@link SSLContext} (clears {@link #caFile}). */
        public Builder sslContext(SSLContext c) {
            this.ssl = c;
            this.caFile = null;
            return this;
        }

        /**
         * Trust the certificates of this PEM file (the server's own certificate, or the CA that
         * signed it) instead of the JDK's trusted roots; the same option as {@link
         * NativeClient.TlsOptions#caFile}. An unreadable file or one with no certificate fails at
         * {@link #build()}. Replaces {@link #sslContext}.
         */
        public Builder caFile(java.nio.file.Path pem) {
            this.caFile = Objects.requireNonNull(pem);
            this.ssl = null;
            return this;
        }

        /**
         * The name the server's certificate must carry, when it is not the host of the URL (the
         * same option as {@link NativeClient.TlsOptions#serverName}). The certificate chain is
         * verified as before, against {@link #caFile} or the JDK's trusted roots. Not with {@link
         * #sslContext}, whose checks are the caller's own.
         */
        public Builder serverName(String name) {
            this.serverName = Objects.requireNonNull(name);
            return this;
        }

        /** Sets the minimum number of retry rounds across configured HA nodes (default {@code 3}). */
        public Builder retries(int n) {
            this.retries = n;
            return this;
        }

        /**
         * How long a request that was not done is tried again (default {@link #DEFAULT_RETRY_FOR},
         * 15 s), in addition to {@link #retries(int)} rounds of the nodes: the request is given up
         * when both are used up. A failover of a pair takes 5.7 s with the server's defaults, more
         * than three rounds of the nodes wait. {@code Duration.ZERO} leaves the count alone.
         */
        public Builder retryFor(Duration d) {
            this.retryFor = Objects.requireNonNull(d);
            return this;
        }

        /**
         * Told of each resend of a request, before the wait (OliviaDB/oliviadb#111): several hooks may be
         * added, each hears every {@link RetryEvent} in order; one that throws does not keep the others
         * from hearing it nor fail the request.
         */
        public Builder onRetry(java.util.function.Consumer<RetryEvent> hook) {
            this.retryHooks.add(Objects.requireNonNull(hook));
            return this;
        }

        /** A W3C {@code traceparent} sent with every request. */
        public Builder traceparent(String t) {
            this.traceparent = t == null ? null : () -> t;
            return this;
        }

        /**
         * A W3C {@code traceparent} asked for of each request (OliviaDB/oliviadb#111): the current
         * span's context of a tracer, so that the server's spans are children of the caller's. It is
         * called once per call, on the calling thread, also for the retries of that call; null (or
         * an exception) sends no header for that request.
         */
        public Builder traceparent(java.util.function.Supplier<String> source) {
            this.traceparent = source;
            return this;
        }

        /** Sets the per-request HTTP timeout (default 30 seconds). */
        public Builder timeout(Duration d) {
            this.timeout = d;
            return this;
        }

        /** Validates builder settings and constructs the immutable {@link OliviaDbClient}; throws {@link IllegalArgumentException} if authentication or TLS options are invalid. */
        public OliviaDbClient build() {
            if ((token != null ? 1 : 0) + (apiKey != null ? 1 : 0) + (tokenSupplier != null ? 1 : 0) != 1) {
                throw new IllegalArgumentException("give one of token, tokenSupplier and apiKey");
            }
            if (serverName != null && ssl != null) {
                throw new IllegalArgumentException("serverName cannot be used with sslContext");
            }
            if (caFile != null || serverName != null) {
                try {
                    ssl = serverName != null
                            ? ServerNameTrust.context(caFile, serverName)
                            : NativeClient.trusting(caFile);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IllegalArgumentException("caFile " + caFile + ": " + e.getMessage(), e);
                } catch (java.nio.file.FileSystemException e) {
                    throw new UncheckedIOException("caFile " + caFile + ": " + e.getMessage(), e);
                } catch (IOException e) {
                    throw new IllegalArgumentException("caFile " + caFile + ": " + e.getMessage(), e);
                }
            }
            return new OliviaDbClient(this);
        }
    }

    // ---- transport ---------------------------------------------------------------

    /** The value of a traceparent source for one request: null when it has none or throws. */
    public static String traceparentOf(java.util.function.Supplier<String> source) {
        try {
            String t = source.get();
            return t == null || t.isEmpty() ? null : t;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * A fresh W3C {@code traceparent} ({@code 00-<trace id>-<parent id>-<flags>}, Trace Context 3.2):
     * a random 16-byte trace id and 8-byte parent id, never all zero. {@code sampled} sets the flag
     * that asks the server to record the trace.
     */
    public static String newTraceparent(boolean sampled) {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        long t1 = random.nextLong();
        long t2 = random.nextLong();
        long p = random.nextLong();
        if (t1 == 0 && t2 == 0) {
            t2 = 1;
        }
        if (p == 0) {
            p = 1;
        }
        return String.format("00-%016x%016x-%016x-%s", t1, t2, p, sampled ? "01" : "00");
    }

    /** The token a request carries, or null with a key or a token given as it is. */
    private String bearer() {
        return tokens == null ? null : tokens.get();
    }

    /** Drops {@code used} after a 401; whether the function now gives another token to send the request with. */
    private boolean renewed(String used) {
        if (used == null) {
            return false;
        }
        tokens.rejected(used);
        return !tokens.get().equals(used);
    }

    private HttpRequest.Builder req(URI base, String path, String tp, String bearer) {
        // A '#' starts a fragment, which is not sent: the request would name another node.
        if (path.indexOf('#') >= 0) {
            throw new IllegalArgumentException(
                    RetryEvent.pathTemplate(path) + ": a '#' cannot be sent in a URL; percent-encode it");
        }
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(base + path))
                .header("authorization", bearer == null ? auth : "Bearer " + bearer)
                .header("accept", "application/json");
        if (tp != null) {
            r.header("traceparent", tp);
        }
        return r;
    }

    private JsonNode send(String method, String path, Object body) {
        return await(method, path, body, null, null, requestAsync(method, path, body));
    }

    /**
     * {@link Async#await} for a request: a thread interrupted while it waits for a write's answer
     * learns that the outcome is unknown, not only that it was interrupted.
     */
    private static <T> T await(
            String method,
            String path,
            Object body,
            String key,
            String txnId,
            java.util.concurrent.CompletableFuture<T> answer) {
        try {
            return Async.await(answer);
        } catch (IllegalStateException e) {
            if (!(e.getCause() instanceof InterruptedException interrupted)
                    || isRead(method, path, key != null || retrySafe(method, path, body), key)) {
                throw e;
            }
            var unknown = OliviaDbException.outcomeUnknown(
                    method + " " + RetryEvent.pathTemplate(path)
                            + ": interrupted while waiting for the answer; the request may have been applied: read"
                            + " before you write again",
                    interrupted);
            TxnId.carry(unknown, txnId);
            throw unknown;
        }
    }

    /**
     * The same route and retry rules as {@link #request}, without waiting for the HTTP exchange.
     * Cancellation or a future timeout stops waiting and cancels the active exchange if possible.
     * It does not roll back a write; verify its outcome before trying it again.
     */
    @Override
    public java.util.concurrent.CompletableFuture<JsonNode> requestAsync(String method, String path, Object body) {
        return requestAsync(method, path, body, null, null);
    }

    @Override
    public JsonNode requestHandled(String method, String path, Object body, String txnId) {
        return await(
                method, path, body, null, txnId, requestAsync(method, path, body, null, Objects.requireNonNull(txnId)));
    }

    /**
     * What became of the write with this handle (spec native-protocol.md 4.15): {@code state} {@code
     * committed}, {@code refused} or {@code never}. {@code never} closes the handle: a first request still on
     * its way is then refused. A retryable conflict ({@code in-progress}), a 503 or a 504 is no outcome: ask
     * again.
     */
    public JsonNode outcome(String txnId) {
        return send("POST", "/v1/txn", args("lookup", true, "txn_id", Objects.requireNonNull(txnId)));
    }

    /** The longest a write waits for the capabilities, and how long no answer is remembered. */
    private static final Duration CAPS_TIMEOUT = Duration.ofSeconds(2);

    private static final long CAPS_RETRY_AFTER = Duration.ofSeconds(30).toNanos();

    /** Whether a node has {@code txn.id}: the answer (null: none came) and until when it holds. */
    private static final class Caps {
        final java.util.concurrent.CompletableFuture<Boolean> has = new java.util.concurrent.CompletableFuture<>();
        volatile boolean failed;
        volatile long until;

        boolean expired() {
            return failed && System.nanoTime() - until >= 0;
        }

        void answer(Boolean value) {
            if (value == null) {
                until = System.nanoTime() + CAPS_RETRY_AFTER;
                failed = true;
            }
            has.complete(value);
        }
    }

    private final java.util.Map<URI, Caps> caps = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether the node at {@code base} has {@code txn.id} ({@code GET /v1/capabilities}, spec 4.15), null
     * when it could not be learnt. One request for all the writes that run at once, a short one, never an
     * error: the answer is kept until a request to the node fails on the way; a request without one, 30 s.
     */
    private java.util.concurrent.CompletableFuture<Boolean> nodeTxnIds(URI base) {
        Caps asked = new Caps();
        Caps kept = caps.compute(base, (k, old) -> old == null || old.expired() ? asked : old);
        if (kept == asked) {
            askTxnIds(base, asked, true);
        }
        return kept.has.copy();
    }

    /**
     * Sends the capability request of {@link #nodeTxnIds}. A 401 says nothing about the node
     * (OliviaDB/oliviadb#1153): it is asked once more with a new token, and no answer is remembered.
     */
    private void askTxnIds(URI base, Caps asked, boolean mayRenew) {
        try {
            String bearer = bearer();
            HttpRequest r = req(base, "/v1/capabilities", null, bearer)
                    .timeout(timeout.compareTo(CAPS_TIMEOUT) < 0 ? timeout : CAPS_TIMEOUT)
                    .build();
            Slot used = acquireSlot();
            java.util.concurrent.CompletableFuture<HttpResponse<String>> call;
            try {
                call = used.client.sendAsync(r, HttpResponse.BodyHandlers.ofString());
            } catch (RuntimeException e) {
                used.release();
                throw e;
            }
            call.whenComplete((resp, failure) -> {
                used.release();
                Boolean has = null;
                if (failure == null && resp.statusCode() == 200) {
                    has = false;
                    for (JsonNode f : parse(resp.body()).path("features")) {
                        has |= TxnId.CAPABILITY.equals(f.asText());
                    }
                } else if (failure == null && resp.statusCode() == 401 && tokens != null) {
                    boolean again = false;
                    try {
                        again = mayRenew && renewed(bearer);
                    } catch (RuntimeException ignored) {
                        // no token: the write itself says so
                    }
                    if (again) {
                        askTxnIds(base, asked, false);
                        return;
                    }
                    caps.remove(base, asked);
                } else if (failure == null && resp.statusCode() / 100 == 4 && resp.statusCode() != 429) {
                    has = false;
                }
                asked.answer(has);
            });
        } catch (RuntimeException e) {
            asked.answer(null);
        }
    }

    /** The transaction handle of one call: the caller's, or one made when a node first takes it. */
    /**
     * The nodes whose connection failed in one call, and the failure that the same request would meet
     * again (a certificate): after one, each other node is tried once (spec transport-errors.md 2.1).
     * One attempt at a time uses it.
     */
    private static final class Failed {
        final java.util.Set<URI> at = java.util.concurrent.ConcurrentHashMap.newKeySet();
        volatile String said;
        volatile IOException cause;
        /** The call was sent once more with a new token after a 401. */
        volatile boolean renewed;
    }

    private static final class Handle {
        String value;
        final boolean given;
        /** The path below {@code /v1/aggregates/} of a write of one node, whose handle is a header. */
        final String node;
        /** The body of a transaction, which carries the handle. */
        final ObjectNode txn;
        /** Whether the last attempt carried it. */
        volatile boolean sent;

        Handle(String value, String node, ObjectNode txn) {
            this.value = value;
            this.given = value != null;
            this.node = node;
            this.txn = txn;
        }
    }

    /**
     * A write under an idempotency key (header {@code Idempotency-Key}, spec {@code schema.md} 6.4). The key
     * is printable ASCII, as a header value is.
     */
    @Override
    public JsonNode requestKeyed(String method, String path, Object body, String key) {
        if (!key.chars().allMatch(c -> c >= 0x20 && c < 0x7f)) {
            throw new IllegalArgumentException("idempotency key: printable ASCII over HTTP (it is sent as a header)");
        }
        return await(method, path, body, key, null, requestAsync(method, path, body, key, null));
    }

    /** Whether a request writes nodes: {@code POST /v1/txn} (not a lookup) or a write of one node. */
    private static boolean writes(String method, String path, Object body) {
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if ("GET".equals(method) || "HEAD".equals(method)) {
            return false;
        }
        return p.startsWith("/v1/aggregates/") || "/v1/txn".equals(p) && !lookup(body);
    }

    private static boolean lookup(Object body) {
        return body instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("lookup"))
                || body instanceof ObjectNode o && o.path("lookup").asBoolean();
    }

    /**
     * The handle a request takes: the caller's (also for a lookup), a fresh one for a write without an
     * idempotency key, else none.
     */
    private static Handle handleOf(String method, String path, Object body, String key, String txnId) {
        boolean write = writes(method, path, body);
        String node = write && path.startsWith("/v1/aggregates/")
                ? path.substring("/v1/aggregates/".length()).split("\\?", 2)[0]
                : null;
        ObjectNode txn = null;
        if (node == null && body != null && "/v1/txn".equals(path) && "POST".equals(method)) {
            txn = JSON.valueToTree(body) instanceof ObjectNode o ? o : null;
        }
        String given = txn == null ? txnId : txn.path("txn_id").textValue();
        if (given == null && (!write || key != null || node == null && (txn == null || !TxnId.wants(txn)))) {
            return null;
        }
        return new Handle(given, node, txn);
    }

    /** The write with its handle, whose unknown outcome carries it. */
    private java.util.concurrent.CompletableFuture<JsonNode> requestAsync(
            String method, String path, Object body, String key, String txnId) {
        Handle handle;
        try {
            handle = handleOf(method, path, body, key, txnId);
        } catch (RuntimeException e) {
            return java.util.concurrent.CompletableFuture.failedFuture(e);
        }
        var answer = exchange(method, path, body, key, handle);
        if (handle == null) {
            return answer;
        }
        var result = new java.util.concurrent.CompletableFuture<JsonNode>();
        Async.track(result, answer);
        answer.whenComplete((v, failure) -> {
            if (failure == null) {
                result.complete(v);
            } else {
                result.completeExceptionally(TxnId.carry(Async.cause(failure), handle.sent ? handle.value : null));
            }
        });
        return result;
    }

    private java.util.concurrent.CompletableFuture<JsonNode> exchange(
            String method, String path, Object body, String key, Handle handle) {
        var result = new java.util.concurrent.CompletableFuture<JsonNode>();
        try {
            // A write under an idempotency key is safe to send again.
            boolean safe = key != null || retrySafe(method, path, body);
            String encoded = body == null ? null : JSON.writeValueAsString(body);
            String tp = traceparent == null ? null : traceparentOf(traceparent);
            sendAttempt(
                    result,
                    method,
                    path,
                    encoded,
                    safe,
                    0,
                    System.nanoTime() + retryFor.toNanos(),
                    new Failed(),
                    tp,
                    false,
                    key,
                    handle);
        } catch (IOException e) {
            result.completeExceptionally(new UncheckedIOException(e));
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
        return result;
    }

    private static final System.Logger LOG = System.getLogger("com.oliviadb.client");
    private final java.util.concurrent.atomic.AtomicBoolean warned429 = new java.util.concurrent.atomic.AtomicBoolean();

    private void sendAttempt(
            java.util.concurrent.CompletableFuture<JsonNode> result,
            String method,
            String path,
            String encoded,
            boolean safe,
            int attempt,
            long deadline,
            Failed failed,
            String tp,
            boolean sentBefore,
            String key,
            Handle handle) {
        if (result.isDone()) {
            return;
        }
        URI base = bases.get(cur);
        if (handle == null) {
            sendTo(
                    base,
                    result,
                    method,
                    path,
                    encoded,
                    safe,
                    attempt,
                    deadline,
                    failed,
                    tp,
                    sentBefore,
                    key,
                    null,
                    encoded,
                    null);
            return;
        }
        var asked = nodeTxnIds(base);
        Async.track(result, asked);
        asked.whenComplete((has, failure) -> {
            if (result.isDone()) {
                return;
            }
            String body = encoded;
            String header = null;
            try {
                // Per node: a node without the capability never gets the handle (spec 4.15).
                handle.sent = Boolean.TRUE.equals(has);
                if (handle.sent) {
                    if (handle.value == null) {
                        handle.value = handle.node == null ? TxnId.forBody(handle.txn) : TxnId.create(handle.node);
                    }
                    if (handle.node != null) {
                        header = handle.value;
                    } else if (!handle.given) {
                        body = JSON.writeValueAsString(handle.txn.deepCopy().put("txn_id", handle.value));
                    }
                } else if (handle.given && has != null) {
                    throw TxnId.none();
                } else if (handle.given) {
                    throw OliviaDbException.unavailable(
                            method + " " + RetryEvent.pathTemplate(path)
                                    + ": not sent: the server's capabilities did not come",
                            null);
                }
            } catch (IOException e) {
                result.completeExceptionally(new UncheckedIOException(e));
                return;
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
                return;
            }
            sendTo(
                    base,
                    result,
                    method,
                    path,
                    encoded,
                    safe,
                    attempt,
                    deadline,
                    failed,
                    tp,
                    sentBefore,
                    key,
                    handle,
                    body,
                    header);
        });
    }

    /** One attempt at the node {@code base}: {@code wire} and {@code txnHeader} are what this node gets. */
    private void sendTo(
            URI base,
            java.util.concurrent.CompletableFuture<JsonNode> result,
            String method,
            String path,
            String encoded,
            boolean safe,
            int attempt,
            long deadline,
            Failed failed,
            String tp,
            boolean sentBefore,
            String key,
            Handle handle,
            String wire,
            String txnHeader) {
        try {
            if (closed) {
                throw new IllegalStateException("the client is closed");
            }
            String bearer;
            try {
                bearer = bearer();
            } catch (RuntimeException e) {
                // A write that was sent and got no answer may have committed, whatever the token function says.
                if (sentBefore && !isRead(method, path, safe, key)) {
                    throw OliviaDbException.outcomeUnknown(
                            method + " " + path + ": no token; an earlier attempt may have been applied", e);
                }
                throw e;
            }
            HttpRequest.Builder r = req(base, path, tp, bearer).timeout(timeout);
            if (key != null) {
                r.header("idempotency-key", key);
            }
            if (txnHeader != null) {
                r.header(TxnId.HEADER, txnHeader);
            }
            if (wire == null) {
                r.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                // A large body waits for the server's go-ahead (RFC 9110, 10.1.1): a server that
                // refuses it (413) answers instead, and that answer is read. Sent blind, the
                // server's close would surface as a failed send, reported as "may have been applied".
                // Over HTTP/2 the server sends no 100 (curl and the JDK wait for it: the JDK for seconds,
                // under load until the request timeout, which then reads as "may have been applied"), so
                // such a request is made over HTTP/1.1, where the server answers the Expect.
                if (wire.length() > EXPECT_CONTINUE_CHARS) {
                    r.version(HttpClient.Version.HTTP_1_1).expectContinue(true);
                }
                r.header("content-type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(wire));
            }
            Slot used = acquireSlot();
            java.util.concurrent.CompletableFuture<HttpResponse<String>> exchange;
            try {
                exchange = used.client.sendAsync(r.build(), HttpResponse.BodyHandlers.ofString());
            } catch (RuntimeException e) {
                used.release();
                throw e;
            }
            exchange.whenComplete((resp, failure) -> used.release());
            Async.track(result, exchange);
            exchange.whenCompleteAsync((resp, failure) -> {
                if (result.isDone()) {
                    return;
                }
                try {
                    int n = bases.size();
                    int budget = retries * n;
                    // Failing over takes seconds: a count of attempts alone gave up before it was done.
                    boolean mayRetry = attempt < budget || System.nanoTime() - deadline < 0;
                    int following = attempt + 1;
                    long delay;
                    boolean sentAny = sentBefore;
                    OliviaDbException lastRefusal = null;
                    if (failure != null) {
                        if (!(Async.cause(failure) instanceof IOException e)) {
                            result.completeExceptionally(Async.cause(failure));
                            return;
                        }
                        boolean isFinal = OliviaDbException.isFinalFailure(e);
                        boolean neverSent = isFinal || notSent(e);
                        caps.remove(base); // asked again on the next connection
                        // An earlier attempt of this call was sent and got no answer (another node, or the
                        // same one before it went away): the call may have been applied whatever the last
                        // attempt did (#659).
                        sentAny = sentBefore || !neverSent;
                        String said = method + " " + RetryEvent.pathTemplate(path) + ": " + said(base, e);
                        if (!neverSent && !safe) {
                            throw OliviaDbException.outcomeUnknown(
                                    said + " (no answer); the request may have been applied: read before you write"
                                            + " again",
                                    e);
                        }
                        // A certificate or TLS failure: each other node is tried once, then it is the answer.
                        failed.at.add(base);
                        if (isFinal) {
                            failed.said = said;
                            failed.cause = e;
                        }
                        if (failed.cause != null ? failed.at.size() >= n : !mayRetry) {
                            // A write that was sent and got no answer may have committed; only a read was
                            // surely not applied (#659).
                            if (sentAny && !isRead(method, path, safe, key)) {
                                throw OliviaDbException.outcomeUnknown(
                                        said + " (no answer); the request may have been applied: send it again under"
                                                + " its step_id or idempotency key, or read before you write again",
                                        e);
                            }
                            if (failed.cause != null) {
                                throw OliviaDbException.unavailable(failed.said, failed.cause);
                            }
                            throw OliviaDbException.unavailable(
                                    neverSent ? said : said + " (no answer; a read, nothing was applied)", e);
                        }
                        next(null);
                        delay = failed.cause == null && following % n == 0 ? Math.min(1000L, 200L * following) : 0;
                    } else {
                        JsonNode v = parse(resp.body());
                        if (resp.statusCode() / 100 == 2) {
                            result.complete(v);
                            return;
                        }
                        OliviaDbException ex = refusal(resp, v);
                        // A 401 is answered before any work: the request goes once more with a new token.
                        if (ex.status() == 401 && !failed.renewed) {
                            boolean again = false;
                            try {
                                again = renewed(bearer);
                            } catch (RuntimeException ignored) {
                                // the function gives no token: the 401 is the answer
                            }
                            if (again) {
                                failed.renewed = true;
                                sendAttempt(
                                        result,
                                        method,
                                        path,
                                        encoded,
                                        safe,
                                        attempt,
                                        deadline,
                                        failed,
                                        tp,
                                        sentBefore,
                                        key,
                                        handle);
                                return;
                            }
                        }
                        if (ex instanceof OliviaDbException.OutcomeUnknownException
                                && !isRead(method, path, safe, key)) {
                            // A write answered 504 outcome-unknown (including retryable REMEMBER) may have committed:
                            // later refusals do not make it "not done" (#1230).
                            sentAny = true;
                        }
                        leave(used, ex);
                        if (!ex.retryable() || !mayRetry) {
                            // A refusal of this copy, retryable or not, says nothing about an earlier one.
                            boolean unsettled = ex.retryable()
                                    || ex.status() == 401
                                    || ex instanceof OliviaDbException.UnavailableException
                                    || ex instanceof OliviaDbException.RateLimitedException;
                            if (unsettled
                                    && sentBefore
                                    && !(ex instanceof OliviaDbException.OutcomeUnknownException)
                                    && !isRead(method, path, safe, key)) {
                                throw OliviaDbException.outcomeUnknown(
                                        method + " " + RetryEvent.pathTemplate(path) + ": " + ex.getMessage()
                                                + "; an earlier attempt may have been applied",
                                        ex);
                            }
                            throw ex;
                        }
                        lastRefusal = ex;
                        next(resp.headers().firstValue("oliviadb-primary").orElse(null));
                        // A move to another node is tried at once; the same node after its Retry-After, or
                        // after the exact wait of retry-after-ms (a 429's whole seconds are rounded up).
                        if (resp.statusCode() == 429 && warned429.compareAndSet(false, true)) {
                            LOG.log(
                                    System.Logger.Level.WARNING,
                                    "{0} {1}: 429 rate-limited by the server (http_limits); waiting before sending"
                                            + " again. Set http_limits on the server for a benchmark or an"
                                            + " internal service.",
                                    method,
                                    RetryEvent.pathTemplate(path));
                        }
                        long exact = resp.headers()
                                .firstValueAsLong("retry-after-ms")
                                .orElse(-1);
                        delay = exact >= 0
                                ? exact
                                : following % n == 0
                                        ? Math.max(
                                                100L,
                                                1000L
                                                        * resp.headers()
                                                                .firstValueAsLong("retry-after")
                                                                .orElse(1))
                                        : 0;
                    }
                    final boolean sentNext = sentAny;
                    retrying(method, path, following, failure != null ? Async.cause(failure) : lastRefusal, delay);
                    java.util.concurrent.CompletableFuture.delayedExecutor(
                                    delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .execute(() -> sendAttempt(
                                    result, method, path, encoded, safe, following, deadline, failed, tp, sentNext, key,
                                    handle));
                } catch (RuntimeException e) {
                    result.completeExceptionally(e);
                }
            });
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
    }

    /** Bodies above this length (in chars, at least this many bytes) are sent after {@code 100 Continue}. */
    private static final int EXPECT_CONTINUE_CHARS = 64 * 1024;

    private void retrying(String method, String path, int attempt, Throwable cause, long delayMs) {
        RetryEvent event = new RetryEvent(method, path, attempt, cause, Duration.ofMillis(delayMs));
        for (var hook : retryHooks) {
            try {
                hook.accept(event);
            } catch (RuntimeException ignored) {
                // a hook cannot fail a request
            }
        }
    }

    private static boolean isRead(String method, String path, boolean safe, String key) {
        return safe && key == null && !("POST".equals(method) && path.startsWith("/v1/memory/remember"));
    }

    /** The node asked, the step that failed, and what failed. */
    private static String said(URI base, IOException e) {
        int port = base.getPort() >= 0 ? base.getPort() : "https".equalsIgnoreCase(base.getScheme()) ? 443 : 80;
        String step = "";
        if (e instanceof javax.net.ssl.SSLHandshakeException) {
            step = "TLS handshake: ";
        } else if (e instanceof javax.net.ssl.SSLException) {
            step = "TLS: ";
        } else if (e instanceof java.net.ConnectException && !unresolved(e)) {
            step = "connection refused or not made: ";
        }
        return base.getHost() + ":" + port + ": " + step + describe(e);
    }

    private static boolean unresolved(Throwable e) {
        for (Throwable c = e; c != null && c != c.getCause(); c = c.getCause()) {
            if (c instanceof java.nio.channels.UnresolvedAddressException) {
                return true;
            }
        }
        return false;
    }

    /**
     * Opens a server-sent event stream. Opening is a read: the same causes are tried again, on the
     * next node first, as for any read.
     */
    private Stream<String> openStream(String path, String lastEventId) {
        String shown = "GET " + RetryEvent.pathTemplate(path);
        String tp = traceparent == null ? null : traceparentOf(traceparent);
        long deadline = System.nanoTime() + retryFor.toNanos();
        Failed seen = new Failed();
        for (int attempt = 0; ; attempt++) {
            if (closed) {
                throw new IllegalStateException("the client is closed");
            }
            URI base = bases.get(cur);
            Slot used = acquireSlot();
            boolean handed = false;
            String bearer = bearer();
            HttpRequest.Builder r = req(base, path, tp, bearer)
                    .setHeader("accept", "text/event-stream")
                    .timeout(timeout)
                    .GET();
            if (lastEventId != null) {
                r.header("last-event-id", lastEventId);
            }
            int n = bases.size();
            boolean mayRetry = attempt < retries * n || System.nanoTime() - deadline < 0;
            int following = attempt + 1;
            long delay;
            OliviaDbException failed;
            try {
                HttpResponse<Stream<String>> resp = used.client.send(r.build(), HttpResponse.BodyHandlers.ofLines());
                if (resp.statusCode() / 100 == 2) {
                    handed = true;
                    return resp.body().onClose(used::release);
                }
                try (Stream<String> lines = resp.body()) {
                    failed = refusal(resp, parse(String.join("\n", lines.toList())));
                }
                if (failed.status() == 401 && !seen.renewed && renewed(bearer)) {
                    seen.renewed = true;
                    continue;
                }
                leave(used, failed);
                if (!failed.retryable() || !mayRetry) {
                    throw failed;
                }
                next(resp.headers().firstValue("oliviadb-primary").orElse(null));
                delay = following % n == 0
                        ? Math.max(
                                100L,
                                1000L
                                        * resp.headers()
                                                .firstValueAsLong("retry-after")
                                                .orElse(1))
                        : 0;
            } catch (IOException e) {
                boolean isFinal = OliviaDbException.isFinalFailure(e);
                failed = OliviaDbException.unavailable(shown + ": " + said(base, e), e);
                seen.at.add(base);
                if (isFinal) {
                    seen.said = shown + ": " + said(base, e);
                    seen.cause = e;
                }
                if (seen.cause != null ? seen.at.size() >= n : !mayRetry) {
                    throw seen.cause != null ? OliviaDbException.unavailable(seen.said, seen.cause) : failed;
                }
                next(null);
                delay = seen.cause == null && following % n == 0 ? Math.min(1000L, 200L * following) : 0;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } finally {
                if (!handed) {
                    used.release();
                }
            }
            retrying("GET", path, following, failed, delay);
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /** A failure before the request was sent: connect refused or timed out, TLS handshake. */
    private static boolean notSent(IOException e) {
        return e instanceof java.net.ConnectException
                || e instanceof java.net.http.HttpConnectTimeoutException
                || e instanceof javax.net.ssl.SSLHandshakeException
                || e instanceof java.net.UnknownHostException;
    }

    private static String describe(IOException e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    /**
     * Whether a request may be sent again after it was sent and no answer came: reads (GET, HEAD and
     * the POST routes that only read), and the one write the server makes idempotent, {@code
     * POST /v1/memory/remember} with a {@code step_id} (the same step sent again replays the first
     * call's result; the server's {@code Idempotency-Key} header is honoured for that route only).
     * Every other write is not: it may have been applied.
     */
    static boolean retrySafe(String method, String path, Object body) {
        if ("GET".equals(method) || "HEAD".equals(method)) {
            return true;
        }
        if (!"POST".equals(method)) {
            return false;
        }
        String p = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        if ("/v1/memory/remember".equals(p)) {
            return body instanceof Map<?, ?> m && m.get("step_id") != null
                    || body instanceof ObjectNode o && o.hasNonNull("step_id");
        }
        return "/v1/txn".equals(p) && lookup(body)
                || p.startsWith("/v1/search/")
                || p.startsWith("/v1/vector-search/")
                || switch (p) {
                    case "/v1/data/recall",
                            "/v1/memory/episodes/list",
                            "/v1/memory/expand",
                            "/v1/memory/export",
                            "/v1/memory/facts/list",
                            "/v1/memory/query",
                            "/v1/memory/read",
                            "/v1/memory/recall",
                            "/v1/memory/search",
                            "/v1/state/get",
                            "/v1/state/get_many",
                            "/v1/state/list",
                            "/v1/state/namespaces",
                            "/v1/state/search",
                            // The Mem0-compatible searches and listings (`POST /v1/memories/` adds: not one of them).
                            "/v2/memories/",
                            "/v2/memories/search/",
                            "/v3/memories/",
                            "/v3/memories/search/",
                            "/v1/aggregates:batch-get",
                            "/v1/aggregates:batchGet",
                            "/v1/admin/subjects/export" -> true;
                    default -> false;
                };
    }

    /** The error of an answer that is not 2xx. A redirect is not followed: the server did not answer. */
    private static OliviaDbException refusal(HttpResponse<?> resp, JsonNode body) {
        int status = resp.statusCode();
        if (status / 100 != 3) {
            return OliviaDbException.of(status, body);
        }
        String to = resp.headers().firstValue("location").map(l -> "to " + l).orElse("without a Location");
        return OliviaDbException.of(
                status,
                JSON.createObjectNode()
                        .put("type", "about:blank")
                        .put("title", "redirect")
                        .put(
                                "detail",
                                "HTTP " + status + ": a redirect " + to
                                        + " is not followed; give the client the server's own address"));
    }

    private void next(String primary) {
        if (primary != null) {
            // A header that is no URL names no node: the next one is tried.
            int i = -1;
            try {
                i = bases.indexOf(URI.create(primary.replaceAll("/+$", "")));
            } catch (IllegalArgumentException ignored) {
                // falls through to the next node
            }
            if (i >= 0) {
                cur = i;
                return;
            }
        }
        cur = (cur + 1) % bases.size();
    }

    private static JsonNode parse(String s) {
        if (s == null || s.isEmpty()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(s);
        } catch (IOException e) {
            ObjectNode p = JSON.createObjectNode();
            p.put("type", "about:blank").put("detail", s).put("retryable", false);
            return p;
        }
    }

    private static ObjectNode args(Object... kv) {
        ObjectNode o = JSON.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                o.set((String) kv[i], JSON.valueToTree(kv[i + 1]));
            }
        }
        return o;
    }

    /**
     * Any route of the network API: {@code path} from {@code /v1}, with its query, already encoded;
     * {@code body} a JSON value or null. The answer's JSON; a failure throws {@link
     * OliviaDbException} after the client's retries and failover. The typed models and queries
     * ({@code com.oliviadb.client.dsl}) send their requests through it.
     */
    @Override
    public JsonNode request(String method, String path, Object body) {
        return send(method, path, body);
    }

    /** Call a route with arguments given as a map (any tool argument the server takes). */
    public JsonNode post(String path, Map<String, ?> arguments) {
        return send("POST", path, arguments);
    }

    // ---- memory ------------------------------------------------------------------

    /** Write an episode and its facts; idempotent per stepId. */
    public JsonNode remember(String thread, String text, String stepId, List<String> entities, List<Fact> facts) {
        return send(
                "POST",
                "/v1/memory/remember",
                args("thread", thread, "text", text, "step_id", stepId, "entities", entities, "facts", facts));
    }

    /** Recalls ranked memory context for {@code query} within {@code budget} tokens ({@code POST /v1/memory/recall}). */
    public RecallResult recall(String query, int budget) {
        return recall(Map.of("query", query, "budget", budget));
    }

    /**
     * Recall that favours the episodes of {@code thread} (it only ranks: the key's other threads stay
     * candidates), or with {@code threadOnly} keeps only the episodes of that thread in the pack (facts
     * and digests carry no thread and are left out). {@code threadOnly} without a thread is refused
     * here, as the server refuses it ({@code thread_only} of {@code /v1/memory/recall}).
     */
    public RecallResult recall(String query, int budget, String thread, boolean threadOnly) {
        if (threadOnly && (thread == null || thread.isEmpty())) {
            throw new IllegalArgumentException("threadOnly needs a thread");
        }
        Map<String, Object> a = new java.util.LinkedHashMap<>();
        a.put("query", query);
        a.put("budget", budget);
        if (thread != null) {
            a.put("thread", thread);
        }
        if (threadOnly) {
            a.put("thread_only", true);
        }
        return recall(a);
    }

    /** Recall with any of the tool's arguments (thread, valid_at, known_at, min_ts, already). Times
     * above 2^53 - 1 come back as decimal strings ({@code JsonNode.asLong()} reads them
     * exactly); arguments take a long or that string. */
    public RecallResult recall(Map<String, ?> arguments) {
        return JSON.convertValue(send("POST", "/v1/memory/recall", arguments), RecallResult.class);
    }

    /** Expands one item reference {@code ref} from a prior recall {@code pack} ({@code POST /v1/memory/expand}). */
    public JsonNode expand(String pack, String ref) {
        return send("POST", "/v1/memory/expand", args("pack", pack, "ref", ref));
    }

    /** Records recall feedback for {@code pack}, including which refs were used and the task {@code outcome} ({@code POST /v1/memory/feedback}). */
    public JsonNode feedback(String pack, List<String> usedRefs, String answer, String outcome) {
        return send(
                "POST",
                "/v1/memory/feedback",
                args("pack", pack, "used_refs", usedRefs, "answer", answer, "outcome", outcome));
    }

    /** Asserts a fact {@code (entity, attr, value)} with optional {@code evidence} and optimistic {@code expectedVersion} ({@code POST /v1/memory/facts}). */
    public JsonNode assertFact(String entity, String attr, String value, String evidence, Long expectedVersion) {
        return send(
                "POST",
                "/v1/memory/facts",
                args(
                        "entity",
                        entity,
                        "attr",
                        attr,
                        "value",
                        value,
                        "evidence",
                        evidence,
                        "expected_version",
                        expectedVersion));
    }

    /** Retracts a previously asserted fact by {@code factId} with an optional {@code reason} ({@code POST /v1/memory/facts/retract}). */
    public JsonNode retract(long factId, String reason) {
        return send("POST", "/v1/memory/facts/retract", args("fact_id", factId, "reason", reason));
    }

    /** Triggers consolidation of older episodes into digests ({@code POST /v1/memory/consolidate}, admin scope). */
    public JsonNode consolidate(Integer coolAfterDays) {
        return send("POST", "/v1/memory/consolidate", args("cool_after_days", coolAfterDays));
    }

    /** Exports all episodes and facts stored for data subject {@code entity} ({@code POST /v1/admin/subjects/export}, admin scope). */
    public JsonNode exportSubject(String entity) {
        return send("POST", "/v1/admin/subjects/export", args("entity", entity));
    }

    /** First call: {input_required, request_state}; after the confirmation, call again with requestState. */
    public JsonNode eraseSubject(String entity, String requestState) {
        return send("POST", "/v1/admin/subjects/erase", args("entity", entity, "request_state", requestState));
    }

    /** The numbered fields of a registered writer layout (read scope). */
    public JsonNode layoutGet(String id) {
        return send("GET", "/v1/layouts/" + URLEncoder.encode(id, StandardCharsets.UTF_8), null);
    }

    /**
     * {@code GET /v1/find/{type}}: ask a node type (its path, {@code Shelf/Book}) by the value of the fields
     * {@code by}; the server chooses the index (none that starts with those fields: 422 {@code no-index}, never a
     * scan). {@code key} lists the values in the order of {@code by}; the answer is a lookup's and its {@code index}
     * names the index used. {@code params} are those of a lookup ({@code limit}, {@code after}, ...).
     */
    public JsonNode find(String type, List<String> by, List<String> key, Map<String, String> params) {
        return Async.await(findAsync(type, by, key, params));
    }

    /** {@link #find} without waiting for the answer. */
    public java.util.concurrent.CompletableFuture<JsonNode> findAsync(
            String type, List<String> by, List<String> key, Map<String, String> params) {
        if (by.isEmpty() || by.size() != key.size()) {
            return java.util.concurrent.CompletableFuture.failedFuture(
                    new IllegalArgumentException("find: one value in key for each field in by"));
        }
        var q = new java.util.TreeMap<String, String>(params);
        q.put("by", String.join(",", by));
        // Each part percent-encoded to be joined by commas, the whole once more as a query value.
        q.put("key", String.join(",", key.stream().map(OliviaDbClient::enc).toList()));
        var url = new StringBuilder("/v1/find/")
                .append(String.join(
                        "/",
                        java.util.Arrays.stream(type.split("/"))
                                .map(OliviaDbClient::enc)
                                .toList()));
        char sep = '?';
        for (var e : q.entrySet()) {
            url.append(sep).append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            sep = '&';
        }
        return requestAsync("GET", url.toString(), null);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** List registered layouts (admin). */
    public JsonNode adminLayouts() {
        return send("GET", "/v1/admin/layouts", null);
    }

    /** Retrieve a registered layout and its sources by id (admin). */
    public JsonNode adminLayouts(String id) {
        return send("GET", "/v1/admin/layouts/" + URLEncoder.encode(id, StandardCharsets.UTF_8), null);
    }

    /**
     * Irreversibly erase an aggregate subject (admin). It needs the confirmation of another principal
     * with the admin scope: this call answers 202 with {@code input_required} and a {@code
     * request_state}; after the other principal confirmed at the URL, call {@link #aggEraseSubject(String,
     * String, String)} with that state.
     */
    public JsonNode aggEraseSubject(String aggregate, String subject) {
        return aggEraseSubject(aggregate, subject, null);
    }

    /** The erasure confirmed by another admin principal: the {@code request_state} of the first call. */
    public JsonNode aggEraseSubject(String aggregate, String subject, String requestState) {
        return send(
                "POST",
                "/v1/admin/aggregates/erase",
                args("aggregate", aggregate, "subject", subject, "request_state", requestState));
    }

    /** The operator report (stats or check; admin). */
    public JsonNode adminReport(String which) {
        if (!"stats".equals(which) && !"check".equals(which)) {
            throw new IllegalArgumentException("the reports are stats and check");
        }
        return send("GET", "/v1/admin/" + which, null);
    }

    /** Compact deleted recall-index entries out of the live files (admin). */
    public JsonNode memoryIndexPurge() {
        return send("POST", "/v1/admin/memory/index/purge", Map.of());
    }

    // ---- paths and layer 1 -----------------------------------------------------------

    /** Reads layer-1 hierarchical path {@code p} ({@code GET /v1/path}). */
    public JsonNode path(String p) {
        return send("GET", "/v1/path?p=" + URLEncoder.encode(p, StandardCharsets.UTF_8), null);
    }

    /** Returns the server's data catalog describing visible aggregates, types, and layouts ({@code GET /v1/data/catalog}). */
    public JsonNode catalog() {
        return send("GET", "/v1/data/catalog", null);
    }

    /** Recalls ranked records from structured data {@code collection} within {@code budget} tokens ({@code POST /v1/data/recall}). */
    public JsonNode dataRecall(String query, int budget, String collection) {
        return send("POST", "/v1/data/recall", args("query", query, "budget", budget, "collection", collection));
    }

    // ---- agent state (namespaced documents) ------------------------------------------

    /**
     * Write a document with explicit options ({@link StatePut#ttlMs(long)},
     * {@link StatePut#expectedRevision(long)}); returns its revision. Prefer this overload over
     * {@link #statePut(List, String, Object, Long, Long)} so TTL and expected revision cannot be
     * transposed.
     */
    public long statePut(List<String> namespace, String key, Object value, StatePut options) {
        Objects.requireNonNull(options, "options");
        return statePut(namespace, key, value, options.ttlMs(), options.expectedRevision());
    }

    /**
     * Write a document; returns its revision (the document's counter; the answer carries it as {@code
     * revision} and, deprecated, as {@code version}). {@code expectedRevision} 0: only if absent. The
     * argument is sent as {@code expected_version}, the name every server release reads.
     */
    public long statePut(List<String> namespace, String key, Object value, Long ttlMs, Long expectedRevision) {
        return send(
                        "POST",
                        "/v1/state/put",
                        args(
                                "namespace",
                                namespace,
                                "key",
                                key,
                                "value",
                                value,
                                "ttl_ms",
                                ttlMs,
                                // The wire name every server release reads: an old one ignores the newer name.
                                "expected_version",
                                expectedRevision))
                .path("revision")
                .asLong();
    }

    /**
     * Write a document with any of the tool's arguments (index, vector, visibility, ...). The
     * argument {@code expected_revision} is sent as {@code expected_version}, the name every server
     * release reads; giving both is an error.
     */
    public long statePut(Map<String, ?> arguments) {
        return send("POST", "/v1/state/put", wireExpectedRevision(arguments))
                .path("revision")
                .asLong();
    }

    /** {@code expected_revision} under its wire name {@code expected_version}; both given is refused. */
    static Map<String, ?> wireExpectedRevision(Map<String, ?> arguments) {
        if (!arguments.containsKey("expected_revision")) {
            return arguments;
        }
        if (arguments.containsKey("expected_version")) {
            throw new IllegalArgumentException(
                    "give expected_revision or its deprecated alias expected_version, not both");
        }
        Map<String, Object> m = new java.util.LinkedHashMap<>(arguments);
        m.put("expected_version", m.remove("expected_revision"));
        return m;
    }

    /**
     * Change one document atomically (an optimistic transaction on the server, retried on
     * conflict): operations {@code {"op": "inc", "path": "/n", "by": 1}}, {@code set},
     * {@code remove}, {@code merge}. Returns {@code {"value", "version", "attempts", "pessimistic"}}.
     */
    public JsonNode stateUpdate(List<String> namespace, String key, List<Map<String, ?>> ops) {
        return send("POST", "/v1/state/update", args("namespace", namespace, "key", key, "ops", ops));
    }

    /** Add a document under a fresh increasing key; returns the key. */
    public String stateAppend(List<String> namespace, Object value) {
        return send("POST", "/v1/state/append", args("namespace", namespace, "value", value))
                .path("key")
                .asText();
    }

    /** The document, or null. */
    public JsonNode stateGet(List<String> namespace, String key) {
        try {
            return send("POST", "/v1/state/get", args("namespace", namespace, "key", key));
        } catch (OliviaDbException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    /** Deletes an agent-state document or prefix subtree ({@code POST /v1/state/delete}) and returns the deleted count. */
    public long stateDelete(List<String> namespace, String key, boolean prefix) {
        return stateDelete(namespace, key, prefix, null);
    }

    /**
     * Deletes one document ({@code key}), or with {@code prefix} every document under the namespace
     * path; returns how many were deleted. {@code visibility} ({@code "private"} or {@code "tenant"},
     * or null) says which of your two documents of one key to delete; without it the private one goes
     * first. A server before 0.7.1 refuses it with a 422 and deletes nothing.
     */
    public long stateDelete(List<String> namespace, String key, boolean prefix, String visibility) {
        return send(
                        "POST",
                        "/v1/state/delete",
                        args(
                                "namespace",
                                namespace,
                                "key",
                                key,
                                "prefix",
                                prefix ? Boolean.TRUE : null,
                                "visibility",
                                visibility))
                .path("deleted")
                .asLong();
    }

    /**
     * Deletes every document of this namespace and of no other ({@code stateDelete(ns, null, true)}
     * also deletes the namespaces below it). One request and all or nothing on a 0.6.4 server
     * ({@code state_delete} with {@code all}); returns how many were deleted. A server that refuses
     * the argument (422, "unknown argument") gets one request per document instead, which is not
     * atomic (OliviaDB/oliviadb#538).
     */
    public long stateClear(List<String> namespace) {
        try {
            return send("POST", "/v1/state/delete", args("namespace", namespace, "all", Boolean.TRUE))
                    .path("deleted")
                    .asLong();
        } catch (OliviaDbException e) {
            if (!(e.status() == 422 && e.detail() != null && e.detail().contains("unknown argument"))) {
                throw e;
            }
        }
        List<String> keys = new java.util.ArrayList<>();
        for (JsonNode i : stateListAll(namespace, false)) {
            keys.add(i.path("key").asText());
        }
        long n = 0;
        for (String k : keys) {
            n += stateDelete(namespace, k, false);
        }
        return n;
    }

    /** Lists up to {@code limit} agent-state documents in {@code namespace} after cursor {@code after} ({@code POST /v1/state/list}). */
    public JsonNode stateList(List<String> namespace, String after, int limit, boolean reverse) {
        return send(
                        "POST",
                        "/v1/state/list",
                        args(
                                "namespace",
                                namespace,
                                "after",
                                after,
                                "limit",
                                limit,
                                "reverse",
                                reverse ? Boolean.TRUE : null))
                .path("items");
    }

    /** Lists up to {@code limit} agent-state namespaces under {@code prefix} up to {@code maxDepth} from offset 0. */
    public JsonNode stateNamespaces(List<String> prefix, Integer maxDepth, int limit) {
        return stateNamespaces(prefix, maxDepth, limit, 0);
    }

    /**
     * A page of namespaces: {@code limit} 1 to 1000 from {@code offset} (at most 10 000; the server's
     * page limits, spec server-limits.md 9).
     */
    public JsonNode stateNamespaces(List<String> prefix, Integer maxDepth, int limit, int offset) {
        return send(
                        "POST",
                        "/v1/state/namespaces",
                        args(
                                "prefix",
                                prefix,
                                "max_depth",
                                maxDepth,
                                "limit",
                                limit,
                                "offset",
                                offset == 0 ? null : offset))
                .path("namespaces");
    }

    /** Search with any of the tool's arguments (namespace_prefix, query, vector, filter, limit, offset, after). */
    public JsonNode stateSearch(Map<String, ?> arguments) {
        return send("POST", "/v1/state/search", arguments).path("items");
    }

    // ---- agent state pages and cursors (spec server-limits.md 9) -----------------------
    //
    // A page holds at most 1000 items; its answer's "next" is the cursor of the following page
    // (null on the last), passed back as "after". Following the cursors reads a namespace, a
    // prefix or a search of any size, each item that stays in place once while others write.

    /** One page of {@link #stateList}: the answer, {@code {"items": [...], "next": cursor or null}}. */
    public JsonNode stateListPage(List<String> namespace, String after, int limit, boolean reverse) {
        return send(
                "POST",
                "/v1/state/list",
                args("namespace", namespace, "after", after, "limit", limit, "reverse", reverse ? Boolean.TRUE : null));
    }

    /** One page of namespaces after a cursor: {@code {"namespaces": [...], "next": cursor or null}}. */
    public JsonNode stateNamespacesPage(List<String> prefix, Integer maxDepth, int limit, String after) {
        return send(
                "POST",
                "/v1/state/namespaces",
                args("prefix", prefix, "max_depth", maxDepth, "limit", limit, "after", after));
    }

    /** One page of a search ({@code arguments} may carry {@code after}): {@code {"items": [...], "next": ...}}. */
    public JsonNode stateSearchPage(Map<String, ?> arguments) {
        return send("POST", "/v1/state/search", arguments);
    }

    /** Every document of a namespace in key order (newest first when {@code reverse}), read lazily in pages of 1000. */
    public Iterable<JsonNode> stateListAll(List<String> namespace, boolean reverse) {
        return () -> new Pages(after -> stateListPage(namespace, after, 1000, reverse), "items", 1000);
    }

    /** Every namespace under {@code prefix} (cut at {@code maxDepth} when given), sorted, read lazily. */
    public Iterable<JsonNode> stateNamespacesAll(List<String> prefix, Integer maxDepth) {
        return () -> new Pages(after -> stateNamespacesPage(prefix, maxDepth, 1000, after), "namespaces", 1000);
    }

    /**
     * Every hit of a search in its order, read lazily in pages of 1000; {@code arguments} as for
     * {@link #stateSearch} without limit, offset and after.
     */
    public Iterable<JsonNode> stateSearchAll(Map<String, ?> arguments) {
        return () -> new Pages(
                after -> {
                    Map<String, Object> a = new LinkedHashMap<>(arguments);
                    a.put("limit", 1000);
                    a.remove("offset");
                    if (after != null) {
                        a.put("after", after);
                    }
                    return stateSearchPage(a);
                },
                "items",
                1000);
    }

    /**
     * The items of every page, passing each page's {@code next} back. A full page without
     * {@code next} comes from a server that does not page with cursors: refused, since the rest
     * could not be read.
     */
    private static final class Pages implements Iterator<JsonNode> {
        private final java.util.function.Function<String, JsonNode> fetch;
        private final String field;
        private final int size;
        private Iterator<JsonNode> page = java.util.Collections.emptyIterator();
        private String after;
        private boolean last;

        Pages(java.util.function.Function<String, JsonNode> fetch, String field, int size) {
            this.fetch = fetch;
            this.field = field;
            this.size = size;
        }

        @Override
        public boolean hasNext() {
            while (!page.hasNext()) {
                if (last) {
                    return false;
                }
                JsonNode r = fetch.apply(after);
                JsonNode items = r.path(field);
                page = items.iterator();
                JsonNode next = r.get("next");
                if (next == null) {
                    if (items.size() >= size) {
                        throw new IllegalStateException("the server answered a full page without next: it does not page"
                                + " with cursors (spec server-limits.md 9)");
                    }
                    last = true;
                } else if (next.isNull()) {
                    last = true;
                } else {
                    after = next.asText();
                }
            }
            return true;
        }

        @Override
        public JsonNode next() {
            if (!hasNext()) {
                throw new java.util.NoSuchElementException();
            }
            return page.next();
        }
    }

    // ---- watches -----------------------------------------------------------------

    /** Creates a server-side watch on memory {@code entities} ({@code POST /v1/watches}) and returns the watch id. */
    public String watchEntities(List<String> entities) {
        return send("POST", "/v1/watches", args("entities", entities))
                .path("id")
                .asText();
    }

    /** Creates a server-side watch on aggregate {@code paths} ({@code POST /v1/watches}) and returns the watch id. */
    public String watchPaths(List<String> paths) {
        return send("POST", "/v1/watches", args("paths", paths)).path("id").asText();
    }

    /** Polls queued events for watch {@code id} ({@code GET /v1/watches/{id}}). */
    public JsonNode watchRead(String id) {
        return send("GET", "/v1/watches/" + URLEncoder.encode(id, StandardCharsets.UTF_8), null);
    }

    /** How long {@link #changeStream} waits for the {@code started} event of a server that may be too old to send one. */
    public static final Duration STARTED_WAIT = Duration.ofSeconds(3);

    /**
     * The change stream under {@code paths} as server-sent events ({@code GET /v1/changes}), opened
     * now: it returns when the server has fixed the stream's start (its {@code started} event), so a
     * write made after this returns is on the stream; {@link ChangeEvents#startPosition()} is that
     * start. A server older than 0.6 sends no such event and nothing until the first change: after
     * {@code wait} the stream is returned with the start unconfirmed, and a write made right after
     * may fall before it.
     */
    public ChangeEvents changeStream(List<String> paths, String from, Duration wait) {
        StringBuilder q = new StringBuilder("/v1/changes?");
        for (String p : paths) {
            q.append("path=")
                    .append(URLEncoder.encode(p, StandardCharsets.UTF_8))
                    .append('&');
        }
        q.append("from=").append(URLEncoder.encode(from, StandardCharsets.UTF_8));
        Stream<String> body = openStream(q.toString(), null);
        return new ChangeEvents(body, wait, OliviaDbClient::parse);
    }

    /** As {@link #changeStream(List, String, Duration)}, waiting {@link #STARTED_WAIT}. */
    public ChangeEvents changeStream(List<String> paths, String from) {
        return changeStream(paths, from, STARTED_WAIT);
    }

    /**
     * Server-sent events of a watch, delivered to {@code onEvent} on the calling thread until
     * it returns false or the stream ends. An {@code error} event of the server is thrown as an
     * {@link OliviaDbException}, not delivered.
     *
     * <p>A connection that is cut raises a retryable {@link OliviaDbException.UnavailableException}: call {@code
     * events} again with the id of the last event. The method returns when {@code onEvent} returns false, or when the
     * server no longer has the watch.
     */
    public void events(String id, String lastEventId, java.util.function.Predicate<WatchEvent> onEvent) {
        try (Stream<String> lines =
                openStream("/v1/watches/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/events", lastEventId)) {
            String eid = null;
            String event = "message";
            List<String> data = new ArrayList<>();
            Iterator<String> it = lines.iterator();
            String line;
            while ((line = nextLine(it)) != null) {
                if (line.isEmpty()) {
                    if ("error".equals(event)) {
                        JsonNode problem = parse(String.join("\n", data));
                        throw OliviaDbException.of(problem.path("status").asInt(503), problem);
                    }
                    if (!data.isEmpty()
                            && !onEvent.test(new WatchEvent(eid == null ? "" : eid, parse(String.join("\n", data))))) {
                        return;
                    }
                    eid = null;
                    event = "message";
                    data.clear();
                } else if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("id:")) {
                    eid = line.substring(3).trim();
                } else if (line.startsWith("data:")) {
                    data.add(line.substring(5).trim());
                }
            }
        }
    }

    /** The next line of an open stream, null at its end; a connection cut inside the answer is retryable. */
    private static String nextLine(Iterator<String> lines) {
        try {
            return lines.hasNext() ? lines.next() : null;
        } catch (java.io.UncheckedIOException e) {
            throw OliviaDbException.unavailable(
                    "the watch stream was dropped: call events again with the last event id", e.getCause());
        }
    }
}
