// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.internal.Async;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What requests go through: an HTTP client (with its failover and retries), an in-process transport
 * (embedded mode) or a native connection.
 */
final class Conn {
    private final JsonTransport http;
    private final NativeTransport nat;
    /** Writer layouts read over HTTP ({@code GET /v1/layouts/{id}}), by id (empty: not known). */
    private final Map<String, java.util.Optional<List<ModelType.Numbered>>> layouts =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Told of every request ({@link Db#observe}); null for none. */
    volatile RequestObserver observer;

    final java.util.concurrent.CopyOnWriteArrayList<RequestObserver> observers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Told when each request starts and ends ({@link Db#instrument}). */
    final java.util.concurrent.CopyOnWriteArrayList<RequestInstrumentation> instrumentation =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private List<RequestInstrumentation.Started> startAll(String operation) {
        if (instrumentation.isEmpty()) {
            return List.of();
        }
        List<RequestInstrumentation.Started> started = new ArrayList<>(instrumentation.size());
        for (RequestInstrumentation i : instrumentation) {
            started.add(i.start(operation));
        }
        return started;
    }

    /** Opens the started requests' scopes in order; the result closes them in reverse order. */
    private static RequestInstrumentation.Scope scopes(List<RequestInstrumentation.Started> started) {
        List<RequestInstrumentation.Scope> open = new ArrayList<>(started.size());
        for (RequestInstrumentation.Started s : started) {
            open.add(s.makeCurrent());
        }
        return () -> {
            for (int k = open.size() - 1; k >= 0; k--) {
                open.get(k).close();
            }
        };
    }

    private static void endAll(List<RequestInstrumentation.Started> started, String outcome, Throwable error) {
        for (RequestInstrumentation.Started s : started) {
            s.end(outcome, error);
        }
    }

    Conn(JsonTransport http) {
        this.http = http;
        this.nat = null;
    }

    Conn(NativeTransport nat) {
        this.http = null;
        this.nat = nat;
    }

    private static String query(Map<String, String> params) {
        if (params.isEmpty()) {
            return "";
        }
        List<String> q = new ArrayList<>();
        params.forEach((k, v) -> q.add(k + "=" + Path.enc(v)));
        return "?" + String.join("&", q);
    }

    /** An {@code Ack} is always a success: a failing route threw before it was made. */
    private static JsonNode checked(NativeClient.Ack a) {
        return a.body;
    }

    /** A node, tree or listing as the network API's JSON (rows given in that form). */
    JsonNode read(Path path, Map<String, String> params, boolean listing) {
        return timed("read", () -> read0(path, params, listing));
    }

    CompletableFuture<JsonNode> readAsync(Path path, Map<String, String> params, boolean listing) {
        return timedAsync(
                "read",
                () -> http != null
                        ? http.requestAsync("GET", "/v1/aggregates/" + path.text() + query(params), null)
                        : Async.map(nat.getAsync(path.text(), params), rows -> rows.toJson(listing)));
    }

    private JsonNode read0(Path path, Map<String, String> params, boolean listing) {
        if (http != null) {
            return http.request("GET", "/v1/aggregates/" + path.text() + query(params), null);
        }
        return nat.get(path.text(), params).toJson(listing);
    }

    JsonNode write(String method, Path path, JsonNode body) {
        return timed("write", () -> write0(method, path, body));
    }

    /** A write of one node under an idempotency key: sent again after an unknown outcome, as a keyed transaction is. */
    JsonNode write(String method, Path path, JsonNode body, String key) {
        Txn.checkKey(key);
        return timed(
                "write",
                () -> resending(() -> http != null
                        ? http.requestKeyed(method, "/v1/aggregates/" + path.text(), body, key)
                        : checked(nat.write(method, path.text(), body, key))));
    }

    /** A write of one node under a transaction handle the caller made. */
    JsonNode writeHandled(String method, Path path, JsonNode body, String txnId) {
        return timed(
                "write",
                () -> http != null
                        ? http.requestHandled(method, "/v1/aggregates/" + path.text(), body, txnId)
                        : checked(nat.writeHandled(method, path.text(), body, txnId)));
    }

    private JsonNode write0(String method, Path path, JsonNode body) {
        if (http != null) {
            return http.request(method, "/v1/aggregates/" + path.text(), body);
        }
        return checked(nat.write(method, path.text(), body));
    }

    /**
     * {@code POST /v1/aggregates:batchGet}: a read, so it is sent again after a lost answer (HTTP
     * client's rule for the POST routes that only read; native route 0x12 is not mutating).
     */
    JsonNode batchGet(JsonNode body) {
        return timed(
                "read",
                () -> http != null
                        ? http.request("POST", "/v1/aggregates:batchGet", body)
                        : checked(nat.batchGet(body)));
    }

    /** {@code POST /v1/vector-search/{index}}: a read. */
    JsonNode vectorSearch(String index, JsonNode body) {
        return timed(
                "search",
                () -> http != null
                        ? http.request("POST", "/v1/vector-search/" + Path.enc(index), body)
                        : checked(nat.vectorSearch(index, body)));
    }

    /** {@code GET /v1/find/{type}} as JSON (OliviaDB/oliviadb#565). */
    JsonNode find(String type, List<String> by, List<String> key, Map<String, String> params) {
        return timed("read", () -> {
            if (http != null) {
                Map<String, String> q = new java.util.LinkedHashMap<>(params);
                q.put("by", String.join(",", by));
                q.put(
                        "key",
                        String.join(
                                ",",
                                key.stream()
                                        .map(k -> java.net.URLEncoder.encode(k, java.nio.charset.StandardCharsets.UTF_8)
                                                .replace("+", "%20"))
                                        .toList()));
                String path = String.join(
                        "/",
                        java.util.Arrays.stream(type.split("/")).map(Path::enc).toList());
                return http.request("GET", "/v1/find/" + path + query(q), null);
            }
            return checked(nat.find(type, by, key, params));
        });
    }

    /** How often a transaction under an idempotency key is sent again after an unknown outcome. */
    private static final int KEYED_RESENDS = 3;

    /**
     * {@code POST /v1/txn}. A transaction under an idempotency key whose outcome is unknown (504, or no answer
     * after sending) is sent again under the key, three times at most: the server answers the stored result or
     * applies it once. A later copy that could not be sent or was not done leaves the outcome of the first unknown
     * (OliviaDB/oliviadb#322, #659).
     */
    JsonNode txn(JsonNode body) {
        return timed("txn", () -> body.has("idempotency_key") ? resending(() -> txn0(body)) : txn0(body));
    }

    /** A request under an idempotency key, sent again while its outcome is unknown. */
    private static JsonNode resending(java.util.function.Supplier<JsonNode> once) {
        OliviaDbException.OutcomeUnknownException unknown = null;
        OliviaDbException lastRefusal = null;
        for (int sent = 0; ; sent++) {
            try {
                return once.get();
            } catch (OliviaDbException e) {
                if (e instanceof OliviaDbException.OutcomeUnknownException u) {
                    unknown = u;
                    lastRefusal = null;
                } else if (unknown != null && e instanceof OliviaDbException.AuthenticationException) {
                    throw withLastRefusal(unknown, e);
                } else if (unknown != null
                        && (e.retryable()
                                || e instanceof OliviaDbException.UnavailableException
                                || e instanceof OliviaDbException.RateLimitedException)) {
                    lastRefusal = e;
                } else {
                    throw e;
                }
            }
            if (sent == KEYED_RESENDS) {
                throw withLastRefusal(unknown, lastRefusal);
            }
            try {
                Thread.sleep(100L << sent);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw withLastRefusal(unknown, lastRefusal);
            }
        }
    }

    private static OliviaDbException.OutcomeUnknownException withLastRefusal(
            OliviaDbException.OutcomeUnknownException first, OliviaDbException then) {
        if (then == null || then == first) {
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
        p.put("type", "outcome-unknown").put("detail", head + "; then " + tail).put("retryable", false);
        return (OliviaDbException.OutcomeUnknownException) OliviaDbException.of(504, p);
    }

    CompletableFuture<JsonNode> txnAsync(JsonNode body) {
        return timedAsync("txn", () -> body.has("idempotency_key") ? keyedAsync(body, 0, null, null) : txn0Async(body));
    }

    private CompletableFuture<JsonNode> txn0Async(JsonNode body) {
        return http != null ? http.requestAsync("POST", "/v1/txn", body) : Async.map(nat.txnAsync(body), Conn::checked);
    }

    private CompletableFuture<JsonNode> keyedAsync(
            JsonNode body, int sent, OliviaDbException.OutcomeUnknownException before, OliviaDbException prevRefusal) {
        return txn0Async(body)
                .handle((v, t) -> {
                    if (t == null) {
                        return CompletableFuture.completedFuture(v);
                    }
                    Throwable cause = t instanceof java.util.concurrent.CompletionException ? t.getCause() : t;
                    if (!(cause instanceof OliviaDbException e)) {
                        return CompletableFuture.<JsonNode>failedFuture(cause);
                    }
                    OliviaDbException.OutcomeUnknownException unknown;
                    OliviaDbException lastRefusal;
                    if (e instanceof OliviaDbException.OutcomeUnknownException u) {
                        unknown = u;
                        lastRefusal = null;
                    } else if (before != null && e instanceof OliviaDbException.AuthenticationException) {
                        return CompletableFuture.<JsonNode>failedFuture(withLastRefusal(before, e));
                    } else if (before != null
                            && (e.retryable()
                                    || e instanceof OliviaDbException.UnavailableException
                                    || e instanceof OliviaDbException.RateLimitedException)) {
                        unknown = before;
                        lastRefusal = e;
                    } else {
                        return CompletableFuture.<JsonNode>failedFuture(e);
                    }
                    if (sent == KEYED_RESENDS) {
                        return CompletableFuture.<JsonNode>failedFuture(withLastRefusal(unknown, lastRefusal));
                    }
                    var later =
                            CompletableFuture.delayedExecutor(100L << sent, java.util.concurrent.TimeUnit.MILLISECONDS);
                    return CompletableFuture.supplyAsync(() -> keyedAsync(body, sent + 1, unknown, lastRefusal), later)
                            .thenCompose(f -> f);
                })
                .thenCompose(f -> f);
    }

    private JsonNode txn0(JsonNode body) {
        if (http != null) {
            return http.request("POST", "/v1/txn", body);
        }
        return checked(nat.txn(body));
    }

    /**
     * A writer layout's fields: the connection's descriptors over the native protocol, {@code GET
     * /v1/layouts/{id}} over HTTP (once per layout); null when neither knows it.
     */
    List<ModelType.Numbered> layoutFields(String id) {
        if (nat != null) {
            List<String[]> f = nat.layoutFields(id);
            return f == null
                    ? askedLayout(id)
                    : f.stream()
                            .map(x -> new ModelType.Numbered(Integer.parseInt(x[0]), x[1], x[2]))
                            .toList();
        }
        return layouts.computeIfAbsent(id, k -> {
                    JsonNode v;
                    try {
                        v = http.request("GET", "/v1/layouts/" + Path.enc(k), null);
                    } catch (OliviaDbException e) {
                        if (e.status() == 404) {
                            return java.util.Optional.empty();
                        }
                        throw e;
                    }
                    return java.util.Optional.of(numbered(v));
                })
                .orElse(null);
    }

    /** A layout no descriptor has described, asked for over the native protocol ({@code LAYOUT_GET}). */
    private List<ModelType.Numbered> askedLayout(String id) {
        return layouts.computeIfAbsent(id, k -> {
                    try {
                        return java.util.Optional.of(numbered(nat.layoutGet(k).body));
                    } catch (OliviaDbException e) {
                        if (e.status() == 404) {
                            return java.util.Optional.empty();
                        }
                        throw e;
                    } catch (UnsupportedOperationException e) {
                        return java.util.Optional.empty();
                    }
                })
                .orElse(null);
    }

    private static List<ModelType.Numbered> numbered(JsonNode v) {
        List<ModelType.Numbered> out = new ArrayList<>();
        for (JsonNode x : v.path("fields")) {
            out.add(new ModelType.Numbered(
                    x.path("number").asInt(),
                    x.path("name").asText(""),
                    x.path("type").asText("")));
        }
        return List.copyOf(out);
    }

    private static final class NeedLayout extends RuntimeException {
        private final String id;

        NeedLayout(String id) {
            super(null, null, false, false);
            this.id = id;
        }
    }

    /** Fetch a missing HTTP writer layout asynchronously, only if the model asks for it. */
    <T> CompletableFuture<T> decodeAsync(Function<Function<String, List<ModelType.Numbered>>, T> decode) {
        try {
            return CompletableFuture.completedFuture(decode.apply(id -> {
                if (http == null) {
                    return layoutFields(id);
                }
                var present = layouts.get(id);
                if (present == null) {
                    throw new NeedLayout(id);
                }
                return present.orElse(null);
            }));
        } catch (NeedLayout missing) {
            var loaded = new CompletableFuture<Void>();
            var request = http.requestAsync("GET", "/v1/layouts/" + Path.enc(missing.id), null);
            Async.track(loaded, request);
            request.whenComplete((v, failure) -> {
                try {
                    if (failure == null) {
                        layouts.putIfAbsent(missing.id, java.util.Optional.of(numbered(v)));
                    } else if (Async.cause(failure) instanceof OliviaDbException e && e.status() == 404) {
                        layouts.putIfAbsent(missing.id, java.util.Optional.empty());
                    } else {
                        loaded.completeExceptionally(Async.cause(failure));
                        return;
                    }
                    loaded.complete(null);
                } catch (RuntimeException e) {
                    loaded.completeExceptionally(e);
                }
            });
            return Async.compose(loaded, v -> decodeAsync(decode));
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    /** One batch of {@code GET /v1/changes}; HTTP only. */
    JsonNode changes(List<String> paths, String from, Integer limit) {
        return timed("changes", () -> changes0(paths, from, limit));
    }

    private JsonNode changes0(List<String> paths, String from, Integer limit) {
        if (http == null) {
            throw new IllegalStateException("a batch of the change stream is an HTTP request (HttpDb)");
        }
        return http.request("GET", changesPath(paths, from, limit), null);
    }

    CompletableFuture<JsonNode> changesAsync(List<String> paths, String from, Integer limit) {
        return timedAsync("changes", () -> http.requestAsync("GET", changesPath(paths, from, limit), null));
    }

    private static String changesPath(List<String> paths, String from, Integer limit) {
        List<String> q = new ArrayList<>();
        paths.forEach(p -> q.add("path=" + Path.enc(p)));
        q.add("from=" + Path.enc(from));
        if (limit != null) {
            q.add("limit=" + limit);
        }
        return "/v1/changes?" + String.join("&", q);
    }

    /** The native protocol's change stream. */
    NativeClient.Changes stream(List<String> paths, String from, int buffer) {
        return nat.changes(paths, from, buffer);
    }

    boolean isNative() {
        return nat != null;
    }

    /** A hit of a lookup: the indexed path, the record's path, its root (null when not shown). */
    record Hit(String path, String record, JsonNode root) {}

    /** A page of an index range: its hits, the {@code next} cursor (null at the end) and the version. */
    record HitPage(List<Hit> hits, String next, long version) {}

    /**
     * The server's capabilities: {@code GET /v1/capabilities}, or the list of the handshake, for
     * which nothing is sent (spec native-protocol.md 4.12).
     */
    JsonNode features() {
        return http != null
                ? http.request("GET", "/v1/capabilities", null).path("features")
                : nat.count(false, "/v1/capabilities", Map.of()).path("features");
    }

    CompletableFuture<JsonNode> featuresAsync() {
        if (http != null) {
            return http.requestAsync("GET", "/v1/capabilities", null).thenApply(a -> a.path("features"));
        }
        try {
            return CompletableFuture.completedFuture(features());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The JSON answer of a {@code count=true} read of a listing or, with {@code lookup}, an index. */
    JsonNode count(boolean lookup, String path, Map<String, String> params) {
        return timed("read", () -> {
            Map<String, String> q = new java.util.LinkedHashMap<>(params);
            q.put("count", "true");
            if (http != null) {
                String head = lookup ? "/v1/lookup/" + Path.enc(path) : "/v1/aggregates/" + path;
                return http.request("GET", head + query(q), null);
            }
            return nat.count(lookup, path, q);
        });
    }

    HitPage lookupPage(String index, Map<String, String> params) {
        return timed("lookup", () -> page0(index, params));
    }

    private HitPage page0(String index, Map<String, String> params) {
        if (http != null) {
            return httpPage(http.request("GET", "/v1/lookup/" + Path.enc(index) + query(params), null));
        }
        return nativePage(nat.lookup(index, params));
    }

    private static HitPage httpPage(JsonNode v) {
        JsonNode n = v.get("next");
        return new HitPage(httpHits(v), n != null && n.isTextual() ? n.textValue() : null, Db.version(v));
    }

    private static HitPage nativePage(NativeClient.Rows rows) {
        return new HitPage(nativeHits(rows), rows.next, rows.version == null ? 0 : rows.version);
    }

    /** The parameters of the next page of a lookup, or an error when the cursor did not advance. */
    private static Map<String, String> after(Map<String, String> params, String next) {
        if (next.equals(params.get("after"))) {
            throw new DecodeException("lookup: the server gave the same next cursor twice");
        }
        Map<String, String> p = new java.util.LinkedHashMap<>(params);
        p.put("after", next);
        return p;
    }

    private static Map<String, String> firstPage(String key) {
        return key.isEmpty() ? Map.of() : Map.of("key", key);
    }

    List<Hit> lookup(String index, String key) {
        return timed("lookup", () -> lookup0(index, key));
    }

    /** Every hit of the key: the server's {@code next} is followed until there is none. */
    CompletableFuture<List<Hit>> lookupAsync(String index, String key) {
        return timedAsync("lookup", () -> allAsync(index, firstPage(key), new ArrayList<>()));
    }

    private CompletableFuture<List<Hit>> allAsync(String index, Map<String, String> params, List<Hit> acc) {
        CompletableFuture<HitPage> page = http != null
                ? Async.map(
                        http.requestAsync("GET", "/v1/lookup/" + Path.enc(index) + query(params), null), Conn::httpPage)
                : Async.map(nat.lookupAsync(index, params), Conn::nativePage);
        return Async.compose(page, p -> {
            acc.addAll(p.hits());
            try {
                return p.next() == null
                        ? CompletableFuture.completedFuture(acc)
                        : allAsync(index, after(params, p.next()), acc);
            } catch (DecodeException e) {
                return CompletableFuture.failedFuture(e);
            }
        });
    }

    /** Every hit of the key: the pages the server answers (100 hits by default) are read to the last. */
    private List<Hit> lookup0(String index, String key) {
        List<Hit> out = new ArrayList<>();
        Map<String, String> params = firstPage(key);
        while (true) {
            HitPage p = page0(index, params);
            out.addAll(p.hits());
            if (p.next() == null) {
                return out;
            }
            params = after(params, p.next());
        }
    }

    private static List<Hit> httpHits(JsonNode v) {
        List<Hit> out = new ArrayList<>();
        for (JsonNode h : v.path("results")) {
            JsonNode r = h.get("root");
            out.add(new Hit(
                    h.path("path").asText(""), h.path("record").asText(""), r != null && r.isObject() ? r : null));
        }
        return out;
    }

    private static List<Hit> nativeHits(NativeClient.Rows rows) {
        List<Hit> out = new ArrayList<>();
        for (NativeClient.Entry e : rows.entries()) {
            if (e.node != null) {
                ObjectNode root = e.node.toJson("", true);
                String record = root.path("path").asText("");
                out.add(new Hit(e.node.hit != null ? e.node.hit : record, record, root));
            } else {
                out.add(new Hit(e.hitPath, e.path, null));
            }
        }
        return out;
    }

    /** A search's hits in the node form, with their scores. */
    List<Map.Entry<JsonNode, Double>> search(String aggregate, JsonNode body) {
        return timed("search", () -> search0(aggregate, body));
    }

    private List<Map.Entry<JsonNode, Double>> search0(String aggregate, JsonNode body) {
        return http != null
                ? httpSearch(http.request("POST", "/v1/search/" + Path.enc(aggregate), body))
                : nativeSearch(nat.search(aggregate, body));
    }

    CompletableFuture<List<Map.Entry<JsonNode, Double>>> searchAsync(String aggregate, JsonNode body) {
        return timedAsync(
                "search",
                () -> http != null
                        ? Async.map(
                                http.requestAsync("POST", "/v1/search/" + Path.enc(aggregate), body), Conn::httpSearch)
                        : Async.map(nat.searchAsync(aggregate, body), Conn::nativeSearch));
    }

    private static List<Map.Entry<JsonNode, Double>> httpSearch(JsonNode v) {
        List<Map.Entry<JsonNode, Double>> out = new ArrayList<>();
        for (JsonNode h : v.path("results")) {
            out.add(Map.entry(h, h.path("score").asDouble(0)));
        }
        return out;
    }

    private static List<Map.Entry<JsonNode, Double>> nativeSearch(NativeClient.Rows rows) {
        List<Map.Entry<JsonNode, Double>> out = new ArrayList<>();
        for (NativeClient.Node n : rows.nodes()) {
            out.add(Map.entry(n.toJson(n.parent == null ? "" : n.parent, true), n.score == null ? 0.0 : n.score));
        }
        return out;
    }

    private <T> CompletableFuture<T> timedAsync(String operation, Supplier<CompletableFuture<T>> f) {
        RequestObserver o = observer;
        var additional = observers.iterator();
        long t0 = System.nanoTime();
        var started = startAll(operation);
        CompletableFuture<T> active;
        try (var scope = scopes(started)) {
            active = f.get();
        } catch (RuntimeException e) {
            active = CompletableFuture.failedFuture(e);
        }
        if (o == null && !additional.hasNext() && started.isEmpty()) {
            return active;
        }
        var result = active.whenComplete((v, failure) -> {
            Throwable cause = Async.cause(failure);
            String outcome = cause == null
                    ? "ok"
                    : cause instanceof OliviaDbException e && e.status() > 0 ? Integer.toString(e.status()) : "error";
            endAll(started, outcome, cause);
            long elapsed = System.nanoTime() - t0;
            if (o != null) {
                o.request(operation, outcome, elapsed);
            }
            additional.forEachRemaining(other -> other.request(operation, outcome, elapsed));
        });
        Async.track(result, active);
        return result;
    }

    private <T> T timed(String operation, java.util.function.Supplier<T> f) {
        RequestObserver o = observer;
        var additional = observers.iterator();
        var started = startAll(operation);
        if (o == null && !additional.hasNext() && started.isEmpty()) {
            return f.get();
        }
        long t0 = System.nanoTime();
        String outcome = "error";
        Throwable failure = null;
        try (var scope = scopes(started)) {
            T v = f.get();
            outcome = "ok";
            return v;
        } catch (OliviaDbException e) {
            outcome = e.status() > 0 ? Integer.toString(e.status()) : "error";
            failure = e;
            throw e;
        } catch (RuntimeException e) {
            failure = e;
            throw e;
        } finally {
            endAll(started, outcome, failure);
            long elapsed = System.nanoTime() - t0;
            if (o != null) {
                o.request(operation, outcome, elapsed);
            }
            while (additional.hasNext()) {
                additional.next().request(operation, outcome, elapsed);
            }
        }
    }

    static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }
}
