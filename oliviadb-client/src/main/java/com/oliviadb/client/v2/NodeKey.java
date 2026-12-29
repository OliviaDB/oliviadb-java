// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/**
 * One level of a node's path, implemented by every generated key record: the node type's path ({@code
 * Customer/Account}) and the {@code key} object. A node is named by the keys of its levels, root first
 * (OliviaDB/oliviadb#565).
 */
public interface NodeKey {
    /** The node type's path ({@code Customer/Account}); its last segment names the level. */
    String tpath();

    /** The {@code key} object (a twin's ordinal as {@code "~"}). */
    ObjectNode toWire();

    /**
     * The wire names of the key parts, in order (a twin's {@code "~"} not among them).
     *
     * @return the names
     */
    default List<String> names() {
        var out = new java.util.ArrayList<String>();
        toWire().fieldNames().forEachRemaining(n -> {
            if (!n.equals("~")) {
                out.add(n);
            }
        });
        return out;
    }

    /**
     * The path of the node the keys name, root first ({@code Customer/C1/Account/A1}).
     *
     * @param keys the keys of the levels
     * @return the path text
     */
    static String path(List<? extends NodeKey> keys) {
        if (keys.isEmpty()) {
            throw new WireException("a node is named by at least one key");
        }
        var out = new java.util.ArrayList<String>();
        for (NodeKey k : keys) {
            var wire = k.toWire();
            var twin = wire.remove("~");
            var level = new StringBuilder();
            var it = wire.elements();
            while (it.hasNext()) {
                var p = it.next();
                if (p.isTextual() && p.textValue().isEmpty()) {
                    throw com.oliviadb.client.internal.Refusals.emptyKey(k.tpath());
                }
                if (level.length() > 0) {
                    level.append(',');
                }
                level.append(KeyText.encodePart(p.isTextual() ? p.textValue() : p.asText()));
            }
            if (twin != null && twin.isTextual()) {
                level.append('~').append(KeyText.encodePart(twin.textValue()));
            }
            String t = k.tpath();
            out.add(KeyText.encodePart(t.substring(t.lastIndexOf('/') + 1)));
            if (level.length() > 0) {
                out.add(level.toString());
            }
        }
        return String.join("/", out);
    }
}
