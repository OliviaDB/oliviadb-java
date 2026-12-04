// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A node of any type ({@code getUntyped}, {@code listUntyped}).
 *
 * @param type the type's name
 * @param path the node's path
 * @param key the key parts as the network API shows them
 * @param fields the fields as the network API shows them
 * @param layout the layout it was written with
 * @param children the children by type, in a tree read (null otherwise)
 */
public record Node(
        String type, String path, JsonNode key, JsonNode fields, String layout, Map<String, List<Node>> children) {
    static Node of(JsonNode v) {
        Map<String, List<Node>> kids = null;
        if (v.path("children").isObject()) {
            kids = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : v.path("children").properties()) {
                List<Node> l = new ArrayList<>();
                for (JsonNode c : e.getValue()) {
                    l.add(of(c));
                }
                kids.put(e.getKey(), l);
            }
        }
        return new Node(
                v.path("type").asText(""),
                v.path("path").asText(""),
                v.path("key"),
                v.path("fields"),
                v.path("layout").asText(""),
                kids);
    }
}
