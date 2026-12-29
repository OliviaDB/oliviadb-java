// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Path;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The requests of the model over the transport it was opened with. */
interface Link {
    JsonNode node(String path, Map<String, String> params);

    JsonNode list(String path, Map<String, String> params);

    /** {@code type} is a node type's path, {@code key} the values as text. */
    JsonNode find(String type, List<String> by, List<String> key, Map<String, String> params);

    /** A read of the index {@code index}, in the form of {@link #find}'s answer. */
    JsonNode lookup(String index, Map<String, String> params);

    /** A write of one node by its route; {@code key} null for none. */
    JsonNode write(String method, String path, JsonNode body, String key);

    JsonNode txn(JsonNode body);

    JsonNode batchGet(JsonNode body);

    /** The fields of a stored layout as name and type, or null when the server does not know it. */
    List<String[]> layout(String id);

    static Link over(JsonTransport http) {
        return new Link() {
            private static String query(Map<String, String> params) {
                if (params.isEmpty()) {
                    return "";
                }
                List<String> q = new ArrayList<>();
                params.forEach((k, v) -> q.add(k + "=" + Path.enc(v)));
                return "?" + String.join("&", q);
            }

            @Override
            public JsonNode node(String path, Map<String, String> params) {
                return http.request("GET", "/v1/aggregates/" + path + query(params), null);
            }

            @Override
            public JsonNode list(String path, Map<String, String> params) {
                return node(path, params);
            }

            @Override
            public JsonNode find(String type, List<String> by, List<String> key, Map<String, String> params) {
                Map<String, String> q = new java.util.LinkedHashMap<>(params);
                q.put("by", String.join(",", by));
                q.put(
                        "key",
                        String.join(
                                ",",
                                key.stream()
                                        .map(k -> URLEncoder.encode(k, StandardCharsets.UTF_8)
                                                .replace("+", "%20"))
                                        .toList()));
                String path = String.join(
                        "/",
                        java.util.Arrays.stream(type.split("/")).map(Path::enc).toList());
                return http.request("GET", "/v1/find/" + path + query(q), null);
            }

            @Override
            public JsonNode lookup(String index, Map<String, String> params) {
                return http.request("GET", "/v1/lookup/" + Path.enc(index) + query(params), null);
            }

            @Override
            public JsonNode write(String method, String path, JsonNode body, String key) {
                String url = "/v1/aggregates/" + path;
                return key == null ? http.request(method, url, body) : http.requestKeyed(method, url, body, key);
            }

            @Override
            public JsonNode txn(JsonNode body) {
                return http.request("POST", "/v1/txn", body);
            }

            @Override
            public JsonNode batchGet(JsonNode body) {
                return http.request("POST", "/v1/aggregates:batchGet", body);
            }

            @Override
            public List<String[]> layout(String id) {
                JsonNode v;
                try {
                    v = http.request("GET", "/v1/layouts/" + Path.enc(id), null);
                } catch (OliviaDbException e) {
                    if (e.status() == 404) {
                        return null;
                    }
                    throw e;
                }
                List<String[]> out = new ArrayList<>();
                v.path("fields")
                        .forEach(f -> out.add(new String[] {
                            f.path("number").asText(),
                            f.path("name").asText(),
                            f.path("type").asText()
                        }));
                return out;
            }
        };
    }

    static Link over(NativeTransport nat) {
        return new Link() {
            @Override
            public JsonNode node(String path, Map<String, String> params) {
                // A fetch is answered as JSON, not as rows (spec native-protocol.md 4.14); this is the
                // transport's read of a JSON answer of the same route.
                return params.containsKey("fetch")
                        ? nat.count(false, path, params)
                        : nat.get(path, params).toJson(false);
            }

            @Override
            public JsonNode list(String path, Map<String, String> params) {
                return nat.get(path, params).toJson(true);
            }

            @Override
            public JsonNode find(String type, List<String> by, List<String> key, Map<String, String> params) {
                return nat.find(type, by, key, params).body;
            }

            @Override
            public JsonNode lookup(String index, Map<String, String> params) {
                NativeClient.Rows rows = nat.lookup(index, params);
                var out = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
                var results = out.putArray("results");
                for (NativeClient.Entry e : rows.entries()) {
                    var hit = results.addObject();
                    if (e.node != null) {
                        var root = e.node.toJson("", true);
                        String record = root.path("path").asText("");
                        hit.put("path", e.node.hit != null ? e.node.hit : record)
                                .put("record", record);
                        hit.set("root", root);
                    } else {
                        hit.put("path", e.hitPath).put("record", e.path);
                    }
                }
                if (rows.next != null) {
                    out.put("next", rows.next);
                }
                if (rows.version != null) {
                    out.put("version", rows.version.toString());
                }
                return out;
            }

            @Override
            public JsonNode write(String method, String path, JsonNode body, String key) {
                return key == null ? nat.write(method, path, body).body : nat.write(method, path, body, key).body;
            }

            @Override
            public JsonNode txn(JsonNode body) {
                return nat.txn(body).body;
            }

            @Override
            public JsonNode batchGet(JsonNode body) {
                return nat.batchGet(body).body;
            }

            @Override
            public List<String[]> layout(String id) {
                return nat.layoutFields(id);
            }
        };
    }
}
