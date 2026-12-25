// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * An operation of a transaction whose {@code returning} values are read as the model {@code M} after the commit:
 * {@code h.in(written)} (OliviaDB/oliviadb#320). {@code Txn.update(path, f, Guards.none().returning())} makes one.
 *
 * @param <M> the generated model
 */
public final class Returning<M> {
    private final int operation;
    private final ModelType<M> type;
    private final String path;

    Returning(int operation, ModelType<M> type, String path) {
        this.operation = operation;
        this.type = type;
        this.path = path;
    }

    /**
     * The node as the update left it, as the generated model.
     *
     * @param w the transaction's answer
     * @return the model
     * @throws IllegalStateException when the write committed but its results were left out, or the operation
     *     answered no values (no {@code returning} was asked)
     */
    public M in(Written w) {
        var results = w.results();
        JsonNode values =
                operation < results.size() ? results.get(operation).json().path("values") : null;
        if (values == null || !values.isObject() || values.isEmpty()) {
            throw new IllegalStateException(
                    "operation " + operation + " answered no values (give Guards.returning() to the update)");
        }
        String at =
                results.get(operation).path() != null ? results.get(operation).path() : path;
        String last = at.substring(at.lastIndexOf('/') + 1);
        int tilde = last.indexOf('~');
        String[] parts = (tilde < 0 ? last : last.substring(0, tilde)).split(",", -1);
        ObjectNode key = JsonNodeFactory.instance.objectNode();
        int i = 0;
        for (var f : type.key().values()) {
            key.put(f.name(), URLDecoder.decode(i < parts.length ? parts[i] : "", StandardCharsets.UTF_8));
            i++;
        }
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("type", type.tpath().substring(type.tpath().lastIndexOf('/') + 1));
        node.put("path", at);
        node.set("key", key);
        node.set("fields", values);
        node.put("layout", type.layout());
        return type.decode(node);
    }
}
