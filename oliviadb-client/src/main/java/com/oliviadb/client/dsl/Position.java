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

    /** Insert after all existing twins with the same key. */
    public static final Position LAST = new Position("last", null);
    /** Insert before all existing twins with the same key. */
    public static final Position FIRST = new Position("first", null);

    /** Insert immediately before the twin identified by raw {@code ordinal}. */
    public static Position before(String ordinal) {
        return new Position("before", ordinal);
    }

    /** Insert immediately after the twin identified by raw {@code ordinal}. */
    public static Position after(String ordinal) {
        return new Position("after", ordinal);
    }

    /**
     * Before the twin {@code id} names by its ordinal (its stable identity, as {@code twinId()} of a
     * node read or of an insert gives it).
     *
     * @throws IllegalArgumentException for {@link Twin#at}, which names no one twin
     */
    public static Position before(Twin id) {
        return new Position("before", ordinalOf(id));
    }

    /** As {@link #before(Twin)}, after it. */
    public static Position after(Twin id) {
        return new Position("after", ordinalOf(id));
    }

    private static String ordinalOf(Twin id) {
        if (!id.suffix().startsWith("~")) {
            throw new IllegalArgumentException("a position is given by a twin's ordinal, not by " + id);
        }
        return id.suffix().substring(1);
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
