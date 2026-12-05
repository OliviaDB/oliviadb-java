// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What requests go through: an HTTP client (with its failover and retries) or a native connection. */
final class Conn {
    private final OliviaDbClient http;
    private final NativeClient nat;
    /** Writer layouts read over HTTP ({@code GET /v1/layouts/{id}}), by id (empty: not known). */
    private final Map<String, java.util.Optional<List<ModelType.Numbered>>> layouts =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Told of every request ({@link Db#observe}); null for none. */
    volatile RequestObserver observer;

    Conn(OliviaDbClient http) {
        this.http = http;
        this.nat = null;
    }

    Conn(NativeClient nat) {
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

    private static JsonNode checked(NativeClient.Ack a) {
        if (a.status >= 200 && a.status < 300) {
            return a.body;
        }
        throw new OliviaDbException(a.status, a.body);
    }

    /** A node, tree or listing as the network API's JSON (rows given in that form). */
    JsonNode read(Path path, Map<String, String> params, boolean listing) {
        return timed("read", () -> read0(path, params, listing));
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

    private JsonNode write0(String method, Path path, JsonNode body) {
        if (http != null) {
            return http.request(method, "/v1/aggregates/" + path.text(), body);
        }
        return checked(nat.write(method, path.text(), body));
    }

    JsonNode txn(JsonNode body) {
        return timed("txn", () -> txn0(body));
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
                    ? null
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
                    List<ModelType.Numbered> out = new ArrayList<>();
                    for (JsonNode x : v.path("fields")) {
                        out.add(new ModelType.Numbered(
                                x.path("number").asInt(),
                                x.path("name").asText(""),
                                x.path("type").asText("")));
                    }
                    return java.util.Optional.of(List.copyOf(out));
                })
                .orElse(null);
    }

    /** One batch of {@code GET /v1/changes}; HTTP only. */
    JsonNode changes(List<String> paths, String from, Integer limit) {
        return timed("changes", () -> changes0(paths, from, limit));
    }

    private JsonNode changes0(List<String> paths, String from, Integer limit) {
        if (http == null) {
            throw new UnsupportedOperationException(
                    "a batch of the change stream is an HTTP request; over the native protocol use stream()");
        }
        List<String> q = new ArrayList<>();
        paths.forEach(p -> q.add("path=" + Path.enc(p)));
        q.add("from=" + Path.enc(from));
        if (limit != null) {
            q.add("limit=" + limit);
        }
        return http.request("GET", "/v1/changes?" + String.join("&", q), null);
    }

    /** The native protocol's change stream. */
    NativeClient.Changes stream(List<String> paths, String from) {
        if (nat == null) {
            throw new UnsupportedOperationException(
                    "the change stream as it comes needs the native protocol; over HTTP read batches with send()");
        }
        return nat.changes(paths, from);
    }

    /** A hit of a lookup: the indexed path, the record's path, its root (null when not shown). */
    record Hit(String path, String record, JsonNode root) {}

    List<Hit> lookup(String index, String key) {
        return timed("lookup", () -> lookup0(index, key));
    }

    private List<Hit> lookup0(String index, String key) {
        List<Hit> out = new ArrayList<>();
        if (http != null) {
            JsonNode v = http.request("GET", "/v1/lookup/" + Path.enc(index) + query(Map.of("key", key)), null);
            for (JsonNode h : v.path("results")) {
                JsonNode r = h.get("root");
                out.add(new Hit(
                        h.path("path").asText(""), h.path("record").asText(""), r != null && r.isObject() ? r : null));
            }
            return out;
        }
        for (NativeClient.Entry e : nat.lookup(index, Map.of("key", key)).entries()) {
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
        List<Map.Entry<JsonNode, Double>> out = new ArrayList<>();
        if (http != null) {
            JsonNode v = http.request("POST", "/v1/search/" + Path.enc(aggregate), body);
            for (JsonNode h : v.path("results")) {
                out.add(Map.entry(h, h.path("score").asDouble(0)));
            }
            return out;
        }
        for (NativeClient.Node n : nat.search(aggregate, body).nodes()) {
            out.add(Map.entry(n.toJson(n.parent == null ? "" : n.parent, true), n.score == null ? 0.0 : n.score));
        }
        return out;
    }

    private <T> T timed(String operation, java.util.function.Supplier<T> f) {
        RequestObserver o = observer;
        if (o == null) {
            return f.get();
        }
        long t0 = System.nanoTime();
        String outcome = "error";
        try {
            T v = f.get();
            outcome = "ok";
            return v;
        } catch (OliviaDbException e) {
            outcome = e.status() > 0 ? Integer.toString(e.status()) : "error";
            throw e;
        } finally {
            o.request(operation, outcome, System.nanoTime() - t0);
        }
    }

    static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }
}
