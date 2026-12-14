// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Objects;

/** A generated, profile-specific set of field comparisons: a transaction check, a listing's filter. */
public abstract class Where {
    /** Comparisons that work for any of the schema's types. */
    public enum Equality {
        EQ,
        NE
    }

    /** Comparisons for numbers, strings, dates and timestamps. */
    public enum Order {
        LT,
        LE,
        GT,
        GE
    }

    private final ObjectNode values = Conn.object();

    protected final void compare(String field, Equality comparison, Object value) {
        add(field, Objects.requireNonNull(comparison).name(), value);
    }

    protected final void compare(String field, Order comparison, Object value) {
        add(field, Objects.requireNonNull(comparison).name(), value);
    }

    private void add(String field, String comparison, Object value) {
        if (values.has(field)) {
            throw new IllegalStateException("check " + field + ": already has a comparison");
        }
        Object encoded = value instanceof Case c ? c.member() : Objects.requireNonNull(value, field);
        values.putObject(field).set(comparison.toLowerCase(java.util.Locale.ROOT), Values.toJson(encoded));
    }

    /** The {@code where} parameter's text. */
    final String text() {
        return body().toString();
    }

    final ObjectNode body() {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("check needs at least one field comparison");
        }
        return values.deepCopy();
    }
}
