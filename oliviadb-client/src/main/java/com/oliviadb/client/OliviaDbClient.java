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
 */
public final class OliviaDbClient implements AutoCloseable, JsonTransport {
    private final java.util.List<URI> bases;
    private volatile int cur;
    private final String auth;
    /** Replaced when a node does not serve: {@link #leave}. */
    private volatile HttpClient http;

    private final HttpClient.Builder httpBuilder;
    /** Every client made, for {@link #close}; a replaced one goes when its last request has. */
    private final java.util.Set<HttpClient> made = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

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
        this.auth = b.token != null ? "Bearer " + b.token : "Token " + b.apiKey;
        HttpClient.Builder hb = HttpClient.newBuilder().connectTimeout(b.timeout);
        if (b.ssl != null) {
            hb.sslContext(b.ssl);
        }
        this.httpBuilder = hb;
        this.http = hb.build();
        made.add(http);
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
        List<HttpClient> all;
        synchronized (made) {
            closed = true;
            all = new ArrayList<>(made);
        }
        for (HttpClient c : all) {
            try {
                HttpClient.class.getMethod("shutdownNow").invoke(c);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // JDK 17 to 20: no HttpClient.shutdownNow; nothing to release by hand
            }
        }
    }

    /**
     * Drops the connections of {@code used} when its node does not serve at all (a standby, or one
     * shutting down): behind one address for several nodes a kept connection stays with the node that
     * refused. {@link HttpClient} has no call to close one connection, so the next request gets a new
     * client.
     */
    private void leave(HttpClient used, OliviaDbException refused) {
        String kind = refused.problem().path("type").asText("");
        kind = kind.substring(kind.lastIndexOf('/') + 1);
        if (refused.status() != 503
                || !refused.retryable()
                || !("unavailable".equals(kind) || "shutting-down".equals(kind))) {
            return;
        }
        synchronized (made) {
            if (!closed && http == used) {
                http = httpBuilder.build();
                made.add(http);
            }
        }
    }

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

    public static final class Builder {
        private final java.util.List<URI> bases;
        private String token;
        private String apiKey;
        private SSLContext ssl;
        private java.nio.file.Path caFile;
        private int retries = 3;
        private Duration retryFor = DEFAULT_RETRY_FOR;
        private java.util.function.Supplier<String> traceparent;
        private final java.util.List<java.util.function.Consumer<RetryEvent>> retryHooks = new java.util.ArrayList<>();
        private Duration timeout = Duration.ofSeconds(30);

        private Builder(java.util.List<URI> bases) {
            this.bases = java.util.List.copyOf(Objects.requireNonNull(bases));
        }

        /** An OAuth access token for this server. */
        public Builder token(String t) {
            this.token = t;
            return this;
        }
        /** An API key (development, Mem0-style clients). */
        public Builder apiKey(String k) {
            this.apiKey = k;
            return this;
        }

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

        public Builder timeout(Duration d) {
            this.timeout = d;
            return this;
        }

        public OliviaDbClient build() {
            if ((token == null) == (apiKey == null)) {
                throw new IllegalArgumentException("give either token or apiKey");
            }
            if (caFile != null) {
                try {
                    ssl = NativeClient.trusting(caFile);
                } catch (java.security.GeneralSecurityException | IOException e) {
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

    private HttpRequest.Builder req(String path, String tp) {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(bases.get(cur) + path))
                .header("authorization", auth)
                .header("accept", "application/json");
        if (tp != null) {
            r.header("traceparent", tp);
        }
        return r;
    }

    private JsonNode send(String method, String path, Object body) {
        return Async.await(requestAsync(method, path, body));
    }

    /**
     * The same route and retry rules as {@link #request}, without waiting for the HTTP exchange.
     * Cancellation or a future timeout stops waiting and cancels the active exchange if possible.
     * It does not roll back a write; verify its outcome before trying it again.
     */
    @Override
    public java.util.concurrent.CompletableFuture<JsonNode> requestAsync(String method, String path, Object body) {
        var result = new java.util.concurrent.CompletableFuture<JsonNode>();
        try {
            boolean safe = retrySafe(method, path, body);
            String encoded = body == null ? null : JSON.writeValueAsString(body);
            String tp = traceparent == null ? null : traceparentOf(traceparent);
            sendAttempt(result, method, path, encoded, safe, 0, System.nanoTime() + retryFor.toNanos(), tp, false);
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
            String tp,
            boolean sentBefore) {
        if (result.isDone()) {
            return;
        }
        try {
            if (closed) {
                throw new IllegalStateException("the client is closed");
            }
            HttpRequest.Builder r = req(path, tp).timeout(timeout);
            if (encoded == null) {
                r.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                // A large body waits for the server's go-ahead (RFC 9110, 10.1.1): a server that
                // refuses it (413) answers instead, and that answer is read. Sent blind, the
                // server's close would surface as a failed send, reported as "may have been applied".
                // Over HTTP/2 the server sends no 100 (curl and the JDK wait for it: the JDK for seconds,
                // under load until the request timeout, which then reads as "may have been applied"), so
                // such a request is made over HTTP/1.1, where the server answers the Expect.
                if (encoded.length() > EXPECT_CONTINUE_CHARS) {
                    r.version(HttpClient.Version.HTTP_1_1).expectContinue(true);
                }
                r.header("content-type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(encoded));
            }
            HttpClient used = http;
            var exchange = used.sendAsync(r.build(), HttpResponse.BodyHandlers.ofString());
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
                        boolean neverSent = notSent(e);
                        // An earlier attempt of this call was sent and got no answer (another node, or the
                        // same one before it went away): the call may have been applied whatever the last
                        // attempt did (#659).
                        sentAny = sentBefore || !neverSent;
                        if (!neverSent && !safe) {
                            throw OliviaDbException.outcomeUnknown(
                                    method + " " + path + ": no answer (" + describe(e)
                                            + "); the request may have been applied: read before you write again",
                                    e);
                        }
                        if (sentAny && (n == 1 || !mayRetry)) {
                            // A write that is safe to send again (remember with a step id) was sent and got no
                            // answer: it may have committed; only a read was surely not applied (#659).
                            if ("POST".equals(method) && path.startsWith("/v1/memory/remember")) {
                                throw OliviaDbException.outcomeUnknown(
                                        method + " " + path + ": no answer (" + describe(e)
                                                + "); the request may have been applied: send it again under its"
                                                + " step_id or read before you write again",
                                        e);
                            }
                        }
                        if (n == 1 || !mayRetry) {
                            throw OliviaDbException.unavailable(
                                    method + " " + path + ": "
                                            + (neverSent ? "" : "no answer (a read, nothing was applied): ")
                                            + describe(e),
                                    e);
                        }
                        next(null);
                        delay = following % n == 0 ? 200L * following : 0;
                    } else {
                        JsonNode v = parse(resp.body());
                        if (resp.statusCode() < 400) {
                            result.complete(v);
                            return;
                        }
                        OliviaDbException ex = OliviaDbException.of(resp.statusCode(), v);
                        leave(used, ex);
                        if (!ex.retryable() || !mayRetry) {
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
                                    path);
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
                                                                .orElse(1)
                                                        * Math.max(1, following / n))
                                        : 0;
                    }
                    final boolean sentNext = sentAny;
                    RetryEvent event = new RetryEvent(
                            method,
                            path,
                            following,
                            failure != null ? Async.cause(failure) : lastRefusal,
                            Duration.ofMillis(delay));
                    for (var hook : retryHooks) {
                        try {
                            hook.accept(event);
                        } catch (RuntimeException ignored) {
                            // a hook cannot fail a request
                        }
                    }
                    java.util.concurrent.CompletableFuture.delayedExecutor(
                                    delay, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .execute(() -> sendAttempt(
                                    result, method, path, encoded, safe, following, deadline, tp, sentNext));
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
        return p.startsWith("/v1/search/")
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
                            "/v1/aggregates:batch-get",
                            "/v1/aggregates:batchGet",
                            "/v1/admin/subjects/export" -> true;
                    default -> false;
                };
    }

    private void next(String primary) {
        if (primary != null) {
            URI p = URI.create(primary.replaceAll("/+$", ""));
            int i = bases.indexOf(p);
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

    public JsonNode expand(String pack, String ref) {
        return send("POST", "/v1/memory/expand", args("pack", pack, "ref", ref));
    }

    public JsonNode feedback(String pack, List<String> usedRefs, String answer, String outcome) {
        return send(
                "POST",
                "/v1/memory/feedback",
                args("pack", pack, "used_refs", usedRefs, "answer", answer, "outcome", outcome));
    }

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

    public JsonNode retract(long factId, String reason) {
        return send("POST", "/v1/memory/facts/retract", args("fact_id", factId, "reason", reason));
    }

    public JsonNode consolidate(Integer coolAfterDays) {
        return send("POST", "/v1/memory/consolidate", args("cool_after_days", coolAfterDays));
    }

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
     * with the admin profile: this call answers 202 with {@code input_required} and a {@code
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

    public JsonNode path(String p) {
        return send("GET", "/v1/path?p=" + URLEncoder.encode(p, StandardCharsets.UTF_8), null);
    }

    public JsonNode catalog() {
        return send("GET", "/v1/data/catalog", null);
    }

    public JsonNode dataRecall(String query, int budget, String collection) {
        return send("POST", "/v1/data/recall", args("query", query, "budget", budget, "collection", collection));
    }

    // ---- agent state (namespaced documents) ------------------------------------------

    /**
     * Write a document; returns its revision (the document's counter; the answer carries it as {@code
     * revision} and, deprecated, as {@code version}). {@code expectedRevision} 0: only if absent. The
     * argument is sent as {@code expected_revision}, the name of the older {@code expected_version}.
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
                                "expected_revision",
                                expectedRevision))
                .path("revision")
                .asLong();
    }

    /**
     * Write a document with any of the tool's arguments (index, vector, visibility, ...). The
     * deprecated argument {@code expected_version} is sent as {@code expected_revision}; both is an
     * error.
     */
    public long statePut(Map<String, ?> arguments) {
        return send("POST", "/v1/state/put", renamedExpectedRevision(arguments))
                .path("revision")
                .asLong();
    }

    /** {@code expected_version} (deprecated) as {@code expected_revision}; both given is refused. */
    static Map<String, ?> renamedExpectedRevision(Map<String, ?> arguments) {
        if (!arguments.containsKey("expected_version")) {
            return arguments;
        }
        if (arguments.containsKey("expected_revision")) {
            throw new IllegalArgumentException(
                    "give expected_revision or its deprecated alias expected_version, not both");
        }
        Map<String, Object> m = new java.util.LinkedHashMap<>(arguments);
        m.put("expected_revision", m.remove("expected_version"));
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

    public long stateDelete(List<String> namespace, String key, boolean prefix) {
        return send(
                        "POST",
                        "/v1/state/delete",
                        args("namespace", namespace, "key", key, "prefix", prefix ? Boolean.TRUE : null))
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

    public String watchEntities(List<String> entities) {
        return send("POST", "/v1/watches", args("entities", entities))
                .path("id")
                .asText();
    }

    public String watchPaths(List<String> paths) {
        return send("POST", "/v1/watches", args("paths", paths)).path("id").asText();
    }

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
        HttpRequest.Builder r = req(q.toString(), traceparent == null ? null : traceparentOf(traceparent))
                .setHeader("accept", "text/event-stream")
                .GET();
        HttpResponse<Stream<String>> resp;
        HttpClient used = http;
        try {
            resp = used.send(r.build(), HttpResponse.BodyHandlers.ofLines());
        } catch (IOException e) {
            throw OliviaDbException.unavailable("GET /v1/changes: " + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        if (resp.statusCode() >= 400) {
            try (Stream<String> lines = resp.body()) {
                OliviaDbException ex =
                        OliviaDbException.of(resp.statusCode(), parse(String.join("\n", lines.toList())));
                leave(used, ex);
                throw ex;
            }
        }
        return new ChangeEvents(resp.body(), wait, OliviaDbClient::parse);
    }

    /** As {@link #changeStream(List, String, Duration)}, waiting {@link #STARTED_WAIT}. */
    public ChangeEvents changeStream(List<String> paths, String from) {
        return changeStream(paths, from, STARTED_WAIT);
    }

    /**
     * Server-sent events of a watch, delivered to {@code onEvent} on the calling thread until
     * it returns false or the stream ends. An {@code error} event of the server is thrown as an
     * {@link OliviaDbException}, not delivered.
     */
    public void events(String id, String lastEventId, java.util.function.Predicate<WatchEvent> onEvent) {
        HttpRequest.Builder r = req(
                        "/v1/watches/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/events",
                        traceparent == null ? null : traceparentOf(traceparent))
                .setHeader("accept", "text/event-stream")
                .GET();
        if (lastEventId != null) {
            r.header("last-event-id", lastEventId);
        }
        HttpResponse<Stream<String>> resp;
        HttpClient used = http;
        try {
            resp = used.send(r.build(), HttpResponse.BodyHandlers.ofLines());
        } catch (IOException e) {
            throw OliviaDbException.unavailable("GET " + r.build().uri().getPath() + ": " + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        try (Stream<String> lines = resp.body()) {
            if (resp.statusCode() >= 400) {
                OliviaDbException ex =
                        OliviaDbException.of(resp.statusCode(), parse(String.join("\n", lines.toList())));
                leave(used, ex);
                throw ex;
            }
            String eid = null;
            String event = "message";
            List<String> data = new ArrayList<>();
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                String line = it.next();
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
}
