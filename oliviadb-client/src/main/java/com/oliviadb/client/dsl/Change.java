// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.model.Outcome;
import java.util.Map;

/**
 * One record of the change stream ({@code docs/network-api.md}, "Change stream"): the node before
 * and after, each as its model.
 *
 * @param <C> what a change's node is
 * @param key the idempotency key: the same for the same change on every copy
 * @param position where to resume after this record: pass it as {@code from} and the stream starts after this
 *     change, which is not delivered again (exclusive)
 * @param path the node's path
 * @param type the node's type
 * @param op {@code insert}, {@code replace} or {@code delete}
 * @param version the version of the change
 * @param before the node before (null for an insert)
 * @param after the node after (null for a delete)
 * @param erased the data subject was erased: no node can be shown ({@code before} and {@code after}
 *     are null, {@code op} is {@code delete}, {@code path} and {@code type} are empty from a server
 *     older than 0.5.4); a plain delete has {@code erased == false}
 */
public record Change<C>(
        String key,
        String position,
        String path,
        String type,
        String op,
        long version,
        C before,
        C after,
        boolean erased) {
    /** What happened to the node, in the words of a write's result: {@code replace} is updated. */
    public Outcome outcome() {
        return Outcome.of(op);
    }

    /**
     * The changed node's typed key ({@code sdk-dsl.md} 3.10).
     *
     * @param <K> the generated key of API 2
     * @param type the key's type ({@code Note.Key.TYPE})
     * @param read its read function ({@code Note.Key::fromWire})
     * @return the key
     */
    public <K extends com.oliviadb.client.v2.NodeKey> K nodeKey(
            com.oliviadb.client.v2.KeyType<K> type,
            java.util.function.Function<com.fasterxml.jackson.databind.JsonNode, K> read) {
        return type.read(path, read);
    }

    /** A change that is not an erasure. */
    public Change(String key, String position, String path, String type, String op, long version, C before, C after) {
        this(key, position, path, type, op, version, before, after, false);
    }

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
        var readers = new java.util.LinkedHashMap<String, CanWatch.Decoder<? extends C>>();
        types.forEach((type, m) -> readers.put(type, m::decode));
        return read(v, readers, layouts);
    }

    static <C> Change<C> read(
            JsonNode v,
            Map<String, CanWatch.Decoder<? extends C>> types,
            java.util.function.Function<String, java.util.List<ModelType.Numbered>> layouts) {
        String t = v.path("type").asText("");
        boolean erased = v.path("erased").asBoolean(false);
        CanWatch.Decoder<? extends C> m = types.get(t);
        if (m == null && !erased) {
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
                erased ? null : side(v, "before", m, layouts),
                erased ? null : side(v, "after", m, layouts),
                erased);
    }

    private static <C> C side(
            JsonNode v,
            String s,
            CanWatch.Decoder<? extends C> m,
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
