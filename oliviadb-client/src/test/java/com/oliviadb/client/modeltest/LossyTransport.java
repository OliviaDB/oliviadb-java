// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** The real transport, which can lose the answers of writes after the server applied them, and counts requests. */
final class LossyTransport implements JsonTransport {
    private final JsonTransport real;
    final AtomicInteger lose = new AtomicInteger();
    final List<String> sent = java.util.Collections.synchronizedList(new ArrayList<>());
    final List<String> writes = java.util.Collections.synchronizedList(new ArrayList<>());

    LossyTransport(JsonTransport real) {
        this.real = real;
    }

    @Override
    public JsonNode request(String method, String path, Object body) {
        return send(method, path, body, null);
    }

    @Override
    public JsonNode requestKeyed(String method, String path, Object body, String key) {
        return send(method, path, body, key);
    }

    private JsonNode send(String method, String path, Object body, String key) {
        sent.add(method + " " + path);
        boolean write =
                !"GET".equals(method) && !path.contains("batchGet") && !(body instanceof JsonNode b && b.has("lookup"));
        if (write) {
            writes.add(method + " " + path + " " + body + " " + key);
        }
        JsonNode answer = key == null ? real.request(method, path, body) : real.requestKeyed(method, path, body, key);
        if (write && lose.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
            throw OliviaDbException.of(
                    504,
                    JsonNodeFactory.instance
                            .objectNode()
                            .put("type", "outcome-unknown")
                            .put("detail", "the answer is lost"));
        }
        return answer;
    }
}
