// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;

/**
 * One record of the change stream ({@code docs/network-api.md}, "Change stream"): the node before
 * and after, each as its model.
 *
 * @param <C> what a change's node is
 * @param key the idempotency key: the same for the same change on every copy
 * @param position where to resume after this record
 * @param path the node's path
 * @param type the node's type
 * @param op {@code insert}, {@code replace} or {@code delete}
 * @param version the version of the change
 * @param before the node before (null for an insert)
 * @param after the node after (null for a delete)
 */
public record Change<C>(
        String key, String position, String path, String type, String op, long version, C before, C after) {
    /**
     * A record in the HTTP JSON form: each side decoded as a node of the record's type, key and
     * layout (the layout of the version shown last).
     */
    public static <C> Change<C> of(JsonNode v, Map<String, ModelType<? extends C>> types) {
        return of(v, types, null);
    }

    /**
     * {@link #of(JsonNode, Map)}, reading a side written with a layout the generated code does not
     * know by the writer layout's fields from {@code layouts}.
     */
    public static <C> Change<C> of(
            JsonNode v,
            Map<String, ModelType<? extends C>> types,
            java.util.function.Function<String, java.util.List<ModelType.Numbered>> layouts) {
        String t = v.path("type").asText("");
        ModelType<? extends C> m = types.get(t);
        if (m == null) {
            throw new DecodeException("a change of type " + t + ", which the generated code does not know");
        }
        String op = v.path("op").asText("");
        if (!"insert".equals(op) && !"replace".equals(op) && !"delete".equals(op)) {
            throw new DecodeException("change op " + op);
        }
        return new Change<>(
                v.path("key").asText(""),
                v.path("position").asText(""),
                v.path("path").asText(""),
                t,
                op,
                Db.version(v),
                side(v, "before", m, layouts),
                side(v, "after", m, layouts));
    }

    private static <C> C side(
            JsonNode v,
            String s,
            ModelType<? extends C> m,
            java.util.function.Function<String, java.util.List<ModelType.Numbered>> layouts) {
        JsonNode f = v.get(s);
        if (f == null || !f.isObject()) {
            return null;
        }
        ObjectNode node = Conn.object();
        node.set("type", v.path("type"));
        node.set("path", v.path("path"));
        node.set("key", v.path("node_key"));
        node.set("fields", f);
        node.set("layout", v.path("layout"));
        return m.decode(node, layouts);
    }
}
