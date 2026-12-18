// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.kafka.connect.sink.SinkRecord;

final class Fixtures {
    private Fixtures() {}

    static final ObjectMapper JSON = new ObjectMapper();

    static SinkRecord rec(String topic, long offset, Object key, Object value) {
        return new SinkRecord(topic, 0, null, key, null, value, offset);
    }

    static Map<String, String> props(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        m.put("oliviadb.url", "https://localhost:8443");
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    static OliviaDbException problem(int status, boolean retryable, String type) {
        var p = JSON.createObjectNode().put("type", type).put("detail", type).put("retryable", retryable);
        return new OliviaDbException(status, (JsonNode) p);
    }

    /**
     * A server that follows the documented behaviour of the aggregate routes (network-api.md,
     * "Your first request"): {@code PUT} inserts or replaces the whole node, {@code DELETE} removes
     * it with everything below it and answers 404 for a node that is not there.
     */
    static final class Memory implements OliviaDbSinkTask.Server {
        final Map<String, Object> nodes = new TreeMap<>();
        final List<String> calls = new ArrayList<>();
        final List<OliviaDbException> failures = new ArrayList<>(); // thrown before the next calls

        @Override
        public void send(String method, String path, Object body) {
            calls.add(method + " " + path);
            if (!failures.isEmpty()) {
                throw failures.remove(0);
            }
            String key = path.substring("/v1/aggregates/".length());
            switch (method) {
                case "PUT" -> nodes.put(key, ((Map<?, ?>) body).get("fields"));
                case "DELETE" -> {
                    if (!nodes.keySet().removeIf(k -> k.equals(key) || k.startsWith(key + "/"))) {
                        throw problem(404, false, "not-found");
                    }
                }
                default -> throw new IllegalArgumentException(method);
            }
        }

        @Override
        public void close() {}
    }
}
