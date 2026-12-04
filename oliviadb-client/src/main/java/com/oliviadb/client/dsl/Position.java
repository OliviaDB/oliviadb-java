// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/** Where an insert puts a new twin among the twins with its key. */
public final class Position {
    private final String kind;
    private final String ordinal;

    private Position(String kind, String ordinal) {
        this.kind = kind;
        this.ordinal = ordinal;
    }

    public static final Position LAST = new Position("last", null);
    public static final Position FIRST = new Position("first", null);

    public static Position before(String ordinal) {
        return new Position("before", ordinal);
    }

    public static Position after(String ordinal) {
        return new Position("after", ordinal);
    }

    /** The request's {@code position} for a new twin whose level is {@code level}; null for last. */
    JsonNode json(String level) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        switch (kind) {
            case "first":
                return f.textNode("first");
            case "before":
            case "after":
                return f.objectNode().put(kind, (level == null ? "" : level) + "~" + ordinal);
            default:
                return null;
        }
    }
}
