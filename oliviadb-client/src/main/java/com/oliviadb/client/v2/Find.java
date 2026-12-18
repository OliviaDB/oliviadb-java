// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * One question of a typed {@code find} (OliviaDB/oliviadb#114), built by generated v2 code for each
 * index a profile may use: the node type, the fields asked by and their values (as the text the
 * request carries). The server chooses the index and refuses (422 {@code no-index}) a question no
 * synchronous index serves. Send {@link #typePath()}, {@link #by()} and {@link #key()} with {@code
 * NativeClient.find} (or {@code GET /v1/find}) and give the answer to {@link #answer(JsonNode)}.
 *
 * @param <T> the generated model of the record's root
 */
public final class Find<T> {
    /**
     * One hit: the node the index leads to and the record's root as the profile shows it.
     *
     * @param path the path of the indexed node ({@code Customer/C1/Card/1})
     * @param record the path of its record ({@code Customer/C1})
     * @param root the root of the record; {@code null} where the profile has no {@code get} of the root
     * @param <T> the model
     */
    public record Hit<T>(String path, String record, T root) {}

    /**
     * The answer of a find.
     *
     * @param index the index the server chose
     * @param hits the hits
     * @param next the {@code after} of the next page, {@code null} after the last
     * @param <T> the model
     */
    public record Answer<T>(String index, List<Hit<T>> hits, String next) {}

    private final String typePath;
    private final List<String> by;
    private final List<String> key;
    private final Function<JsonNode, T> root;

    public Find(String typePath, List<String> by, List<String> key, Function<JsonNode, T> root) {
        if (by.isEmpty() || by.size() != key.size()) {
            throw new WireException("find: one value in key for each field in by");
        }
        this.typePath = typePath;
        this.by = List.copyOf(by);
        this.key = List.copyOf(key);
        this.root = root;
    }

    /** The node type's path, the {@code {type}} of the request. */
    public String typePath() {
        return typePath;
    }

    /** The fields asked by, in the order of {@link #key()}. */
    public List<String> by() {
        return by;
    }

    /** The values of the fields, as the text the request carries. */
    public List<String> key() {
        return key;
    }

    /** Reads the JSON answer of the request. */
    public Answer<T> answer(JsonNode v) {
        var results = v.get("results");
        if (results == null || !results.isArray()) {
            throw new WireException("find answer: results is missing");
        }
        var hits = new ArrayList<Hit<T>>();
        for (var r : results) {
            var node = r.get("root");
            hits.add(new Hit<>(
                    text(r, "path"), text(r, "record"), node == null || node.isNull() ? null : root.apply(node)));
        }
        var next = v.get("next");
        return new Answer<>(
                text(v, "index"), List.copyOf(hits), next != null && next.isTextual() ? next.asText() : null);
    }

    private static String text(JsonNode n, String what) {
        var x = n.get(what);
        if (x == null || !x.isTextual()) {
            throw new WireException("find answer: " + what + " is missing");
        }
        return x.asText();
    }
}
