// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Objects;

/** A generated, profile-specific set of field comparisons: a transaction check, a listing's filter. */
public abstract class Where {
    /** Comparisons that work for any of the schema's types. */
    public enum Equality {
        /** Equal ({@code =}). */
        EQ,
        /** Not equal ({@code !=}). */
        NE
    }

    /** Comparisons for numbers, strings, dates and timestamps. */
    public enum Order {
        /** Strictly less than ({@code <}). */
        LT,
        /** Less than or equal ({@code <=}). */
        LE,
        /** Strictly greater than ({@code >}). */
        GT,
        /** Greater than or equal ({@code >=}). */
        GE
    }

    private final ObjectNode values = Conn.object();

    protected final void compare(String field, Equality comparison, Object value) {
        add(field, Objects.requireNonNull(comparison).name(), value);
    }

    protected final void compare(String field, Order comparison, Object value) {
        add(field, Objects.requireNonNull(comparison).name(), value);
    }

    /** {@code EQ}: the optional field has no value; {@code NE}: it has one. */
    protected final void compareNull(String field, Equality comparison) {
        set(
                field,
                Objects.requireNonNull(comparison).name(),
                com.fasterxml.jackson.databind.node.NullNode.getInstance());
    }

    private void add(String field, String comparison, Object value) {
        if (value instanceof Operand o) {
            set(field, comparison, o.wire());
            return;
        }
        Object encoded = value instanceof Case c ? c.member() : Objects.requireNonNull(value, field);
        set(field, comparison, Values.toJson(encoded));
    }

    private void set(String field, String comparison, com.fasterxml.jackson.databind.JsonNode value) {
        // Several comparisons of one field all hold (native-protocol.md 4.6): a range is GE and LT.
        ObjectNode of = values.has(field) ? (ObjectNode) values.get(field) : null;
        String op = comparison.toLowerCase(java.util.Locale.ROOT);
        if (of != null && of.has(op)) {
            throw new IllegalStateException("check " + field + ": already has the comparison " + comparison);
        }
        (of != null ? of : values.putObject(field)).set(op, value);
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
