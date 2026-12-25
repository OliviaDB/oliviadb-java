// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * A write's answer: the version it was committed at, one {@link Result} per operation, and {@code replayed}
 * (a transaction sent under an idempotency key that answered the stored result; null without a key).
 *
 * @param version the commit version
 * @param results what each operation did
 * @param replayed whether the answer was stored, or null
 */
public record Written(Version version, List<Result> results, Boolean replayed) {
    /**
     * What one operation did.
     *
     * @param op {@code insert}, {@code update}, {@code delete}...
     * @param path the node's path, or null
     * @param values the values {@code returning} asked for, or null
     */
    public record Result(String op, String path, JsonNode values) {}

    /**
     * An operation of a transaction whose {@code returning} values are read as {@code T} after the commit.
     *
     * @param index the operation's place
     * @param read the generated read function ({@code Customer::fromWire})
     * @param keys the node's keys
     * @param <T> the read type
     */
    public record Handle<T>(int index, Function<JsonNode, T> read, List<? extends NodeKey> keys) {}

    /**
     * Reads the answer of a write.
     *
     * @param v the JSON answer
     * @return the answer
     */
    public static Written fromWire(JsonNode v) {
        var rs = new ArrayList<Result>();
        for (JsonNode r : v.path("results")) {
            rs.add(new Result(
                    r.path("op").asText(""),
                    r.hasNonNull("path") ? r.path("path").asText() : null,
                    r.hasNonNull("values") ? r.get("values") : null));
        }
        return new Written(
                Version.member(v, "version"),
                List.copyOf(rs),
                v.path("replayed").isBoolean() ? v.path("replayed").asBoolean() : null);
    }

    /**
     * The node an operation answered ({@code returning}), as the generated read type.
     *
     * @param h the handle
     * @param <T> the read type
     * @return the node
     */
    public <T> T get(Handle<T> h) {
        if (h.index() < 0
                || h.index() >= results.size()
                || results.get(h.index()).values() == null) {
            throw new WireException("operation " + h.index() + " answered no values (ask for returning)");
        }
        var node = JsonNodeFactory.instance.objectNode();
        NodeKey last = h.keys().get(h.keys().size() - 1);
        String at = results.get(h.index()).path();
        node.set("key", at != null ? keyOfPath(last, at) : last.toWire());
        node.set("fields", results.get(h.index()).values());
        return h.read().apply(node);
    }

    /** The key object of the node an answer's path names (an auto-key insert learns its key this way). */
    private static ObjectNode keyOfPath(NodeKey key, String path) {
        List<String> names = key.names();
        String last = path.substring(path.lastIndexOf('/') + 1);
        int tilde = last.indexOf('~');
        String[] parts = (tilde < 0 ? last : last.substring(0, tilde)).split(",", -1);
        if (parts.length != names.size()) {
            throw new WireException(
                    "the answer's path " + path + " has " + parts.length + " key parts, " + names.size() + " expected");
        }
        var out = JsonNodeFactory.instance.objectNode();
        for (int i = 0; i < parts.length; i++) {
            out.put(names.get(i), KeyText.decodePart(parts[i]));
        }
        if (tilde >= 0) {
            out.put("~", KeyText.decodePart(last.substring(tilde + 1)));
        }
        return out;
    }
}
