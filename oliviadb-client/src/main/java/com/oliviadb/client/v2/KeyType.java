// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * A node type's key without a value: its path and the wire names of its key parts. Generated key records have one
 * ({@code AccountKey.TYPE}); {@code insertAuto} takes it for a type whose last key part the server assigns, and the
 * typed read of the answer takes the key from the answer's path (OliviaDB/oliviadb#565).
 *
 * @param tpath the node type's path ({@code Customer/Account})
 * @param names the wire names of the key parts, in order
 * @param <K> the generated key record; {@code insertAuto} asks it for {@link CanInsert}
 */
public record KeyType<K extends NodeKey>(String tpath, List<String> names) implements NodeKey {
    @Override
    public ObjectNode toWire() {
        throw new WireException(tpath + ": a key type has no key value (the server assigns it)");
    }

    /**
     * The key of the node {@code path} names, whose types must be this type's.
     *
     * @param path a node's path in the request form, or null
     * @param read the generated read function of the key
     * @return the key
     */
    public K read(String path, java.util.function.Function<com.fasterxml.jackson.databind.JsonNode, K> read) {
        if (path == null || path.isEmpty()) {
            throw new WireException("the record has no path, so no key");
        }
        String[] segments = path.split("/", -1);
        var types = new java.util.ArrayList<String>();
        for (int i = 0; i < segments.length; i += 2) {
            types.add(segments[i]);
        }
        if (segments.length % 2 != 0 || !String.join("/", types).equals(tpath)) {
            throw new WireException("the path " + path + " is not of a " + tpath + " node");
        }
        return read.apply(keyOfPath(this, path));
    }

    /** The key object of the node an answer's path names (an auto-key insert learns its key this way). */
    static ObjectNode keyOfPath(NodeKey key, String path) {
        List<String> names = key.names();
        String last = path.substring(path.lastIndexOf('/') + 1);
        int tilde = last.indexOf('~');
        String text = tilde < 0 ? last : last.substring(0, tilde);
        String[] parts = names.isEmpty() && text.isEmpty() ? new String[0] : text.split(",", -1);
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
