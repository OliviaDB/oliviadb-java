// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.DecodeException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

/**
 * A {@code ref} field of the items of a page, made by the generated {@code ...Include} classes: {@code V2Db.include}
 * reads the nodes it names (spec sdk-dsl 3.7).
 *
 * @param target the type path of the target ({@code Account/Txn})
 * @param ref the reference's text of one item; null when unset
 * @param read the generated read of the target
 * @param <T> the item type
 * @param <R> the target's read type
 */
public record Include<T, R>(String target, Function<T, String> ref, Function<JsonNode, R> read) {
    /**
     * Reads the targets of a page; {@code V2Db.include} calls it.
     *
     * @param page the page
     * @param batchGet one {@code POST /v1/aggregates:batchGet}
     * @return the page with its targets
     */
    public Included<T, R> read(Page<T> page, Function<ObjectNode, JsonNode> batchGet) {
        var texts = new LinkedHashSet<String>();
        for (T item : page.items()) {
            String text = ref.apply(item);
            if (text != null && !text.isEmpty()) {
                texts.add(text);
            }
        }
        var all = List.copyOf(texts);
        Listing<T, ?, ?> listing = page.listing();
        boolean pinned = listing.stateAllowed() || listing.required();
        var targets = new LinkedHashMap<String, R>();
        var failed = new LinkedHashMap<String, OliviaDbException>();
        for (int from = 0; from < all.size(); from += 100) {
            List<String> chunk = all.subList(from, Math.min(from + 100, all.size()));
            ObjectNode body = JsonNodeFactory.instance.objectNode();
            var paths = body.putArray("paths");
            chunk.forEach(t -> paths.add(path(t)));
            if (pinned) {
                body.put("as_of", page.version().toString());
            }
            JsonNode v = batchGet.apply(body);
            JsonNode results = v.path("results");
            if (!results.isArray() || results.size() != chunk.size()) {
                throw new DecodeException("batchGet: " + v + " for " + chunk.size() + " paths");
            }
            for (int i = 0; i < chunk.size(); i++) {
                JsonNode r = results.get(i);
                int status = r.path("status").asInt();
                if (status == 200) {
                    targets.put(chunk.get(i), read.apply(r.path("node")));
                    continue;
                }
                OliviaDbException error = OliviaDbException.of(status, r.path("error"));
                if (listing.required() && !listing.stateAllowed()) {
                    throw error;
                }
                failed.put(chunk.get(i), error);
            }
        }
        boolean oneState = page.oneState() && (listing.stateAllowed() || all.isEmpty());
        return new Included<>(page, targets, failed, oneState);
    }

    private String path(String text) {
        String[] types = target.split("/");
        String[] keys = text.split("/", -1);
        if (types.length != keys.length) {
            throw new DecodeException("a reference to " + target + " names " + types.length + " levels, got " + text);
        }
        var parts = new ArrayList<String>();
        for (int i = 0; i < types.length; i++) {
            parts.add(types[i] + "/" + keys[i]);
        }
        return String.join("/", parts);
    }
}
