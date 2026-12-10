// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
public final class OliviaDbClient implements AutoCloseable {
    private final java.util.List<URI> bases;
    private volatile int cur;
    private final String auth;
    private final HttpClient http;
    private final int retries;
    private final String traceparent;
    private final Duration timeout;
    static final ObjectMapper JSON = new ObjectMapper();

    private OliviaDbClient(Builder b) {
        this.bases = b.bases.stream()
                .map(u -> URI.create(u.toString().replaceAll("/+$", "")))
                .toList();
        this.auth = b.token != null ? "Bearer " + b.token : "Token " + b.apiKey;
        HttpClient.Builder hb = HttpClient.newBuilder().connectTimeout(b.timeout);
        if (b.ssl != null) {
            hb.sslContext(b.ssl);
        }
        this.http = hb.build();
        this.retries = b.retries;
        this.traceparent = b.traceparent;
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
        closed = true;
        try {
            HttpClient.class.getMethod("shutdownNow").invoke(http);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // JDK 17 to 20: no HttpClient.shutdownNow; nothing to release by hand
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
        private String traceparent;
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

        public Builder traceparent(String t) {
            this.traceparent = t;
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

    private HttpRequest.Builder req(String path) {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(bases.get(cur) + path))
                .header("authorization", auth)
                .header("accept", "application/json");
        if (traceparent != null) {
            r.header("traceparent", traceparent);
        }
        return r;
    }

    private JsonNode send(String method, String path, Object body) {
        if (closed) {
            throw new IllegalStateException("the client is closed");
        }
        String b;
        try {
            b = body == null ? null : JSON.writeValueAsString(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int n = bases.size();
        // With several nodes every one gets its turn before the retries run out.
        int budget = retries * n;
        for (int attempt = 0; ; ) {
            HttpRequest.Builder r = req(path).timeout(timeout);
            if (b != null) {
                r.header("content-type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(b));
            } else {
                r.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> resp;
            try {
                resp = http.send(r.build(), HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                // Before the request left this machine (no connection, no TLS): nothing was
                // applied, any request may go to the next node. After that the node may have
                // applied it: only a request that does no harm twice is sent again, any other
                // ends as "outcome unknown" (the caller reads before it writes again).
                boolean notSent = notSent(e);
                boolean again = notSent || retrySafe(method, path, body);
                if (!again) {
                    throw OliviaDbException.outcomeUnknown(
                            method + " " + path + ": no answer (" + describe(e)
                                    + "); the request may have been applied: read before you write again",
                            e);
                }
                if (n == 1 || attempt >= budget) {
                    throw OliviaDbException.unavailable(
                            method + " " + path + ": "
                                    + (notSent ? "" : "no answer (a read, nothing was applied): ")
                                    + describe(e),
                            e);
                }
                attempt++;
                next(null);
                if (attempt % n == 0) {
                    pause(200L * attempt);
                }
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            JsonNode v = parse(resp.body());
            if (resp.statusCode() < 400) {
                return v;
            }
            OliviaDbException ex = OliviaDbException.of(resp.statusCode(), v);
            if (ex.retryable() && attempt < budget) {
                attempt++;
                next(resp.headers().firstValue("oliviadb-primary").orElse(null));
                // A move to another node is tried at once; the same node after its Retry-After.
                if (n == 1 || attempt % n == 0) {
                    long s = resp.headers().firstValueAsLong("retry-after").orElse(1);
                    pause(1000L * s * Math.max(1, attempt / n));
                }
                continue;
            }
            throw ex;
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
        return p.startsWith("/v1/search/")
                || switch (p) {
                    case "/v1/data/recall",
                            "/v1/memory/expand",
                            "/v1/memory/query",
                            "/v1/memory/read",
                            "/v1/memory/recall",
                            "/v1/memory/search",
                            "/v1/state/get",
                            "/v1/state/list",
                            "/v1/state/namespaces",
                            "/v1/state/search",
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

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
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

    /** Write a document; returns its version. expectedVersion 0: only if absent. */
    public long statePut(List<String> namespace, String key, Object value, Long ttlMs, Long expectedVersion) {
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
                                "expected_version",
                                expectedVersion))
                .path("version")
                .asLong();
    }

    /** Write a document with any of the tool's arguments (index, vector, visibility, ...). */
    public long statePut(Map<String, ?> arguments) {
        return send("POST", "/v1/state/put", arguments).path("version").asLong();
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

    /**
     * Server-sent events of a watch, delivered to {@code onEvent} on the calling thread until
     * it returns false or the stream ends.
     */
    public void events(String id, String lastEventId, java.util.function.Predicate<WatchEvent> onEvent) {
        HttpRequest.Builder r = req("/v1/watches/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/events")
                .header("accept", "text/event-stream")
                .GET();
        if (lastEventId != null) {
            r.header("last-event-id", lastEventId);
        }
        HttpResponse<Stream<String>> resp;
        try {
            resp = http.send(r.build(), HttpResponse.BodyHandlers.ofLines());
        } catch (IOException e) {
            throw OliviaDbException.unavailable("GET " + r.build().uri().getPath() + ": " + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        try (Stream<String> lines = resp.body()) {
            if (resp.statusCode() >= 400) {
                throw OliviaDbException.of(resp.statusCode(), parse(String.join("\n", lines.toList())));
            }
            String eid = null;
            List<String> data = new ArrayList<>();
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                String line = it.next();
                if (line.isEmpty()) {
                    if (!data.isEmpty()
                            && !onEvent.test(new WatchEvent(eid == null ? "" : eid, parse(String.join("\n", data))))) {
                        return;
                    }
                    eid = null;
                    data.clear();
                } else if (line.startsWith("id:")) {
                    eid = line.substring(3).trim();
                } else if (line.startsWith("data:")) {
                    data.add(line.substring(5).trim());
                }
            }
        }
    }
}
