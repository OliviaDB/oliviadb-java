// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.AbstractMap;
import java.util.Map;
import java.util.Set;

/**
 * The values of one node as the runtime decoded them, by the language's names, as a generated
 * decoder reads them: {@code r -> new Account(r.str("number"), r.int64("nextSeq"))}. A value that is
 * missing or of another Java type than the accessor's is a {@link DecodeException} that names the
 * type, the node and the field (<code>Account/A-1.next_seq: ...</code>), not a bare
 * {@code NullPointerException} or {@code ClassCastException}. It is also a read-only {@code Map}
 * (generated code of earlier releases reads it with {@code m.get(name)}).
 */
public final class Row extends AbstractMap<String, Object> {
    private final Map<String, Object> values;
    private final String where;
    private final Map<String, String> schemaNames;
    private Path path;

    /**
     * @param values the decoded values by the language's names
     * @param where the node's path (or its type's path when the answer has none)
     * @param schemaNames the schema's name of each field by the language's name (for messages)
     */
    /** Creates a decoded untyped row backed by {@code values}, diagnostic location {@code where}, and optional {@code schemaNames}. */
    public Row(Map<String, Object> values, String where, Map<String, String> schemaNames) {
        this.values = values;
        this.where = where;
        this.schemaNames = schemaNames;
    }

    /** Sets the node's path, which the answer names; called once, by the decoder. */
    Row located(Path p) {
        this.path = p;
        return this;
    }

    /**
     * The node's path as the answer names it ({@code Customer/C9/Note/~02}): what a model keeps as
     * its {@code path} component, so a child read in a tree can be addressed. Null when the answer
     * did not name it.
     */
    public Path path() {
        return path;
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
        return java.util.Collections.unmodifiableMap(values).entrySet();
    }

    @Override
    public Object get(Object key) {
        return values.get(key);
    }

    private DecodeException bad(String name, String what) {
        return new DecodeException(where + "." + schemaNames.getOrDefault(name, name) + ": " + what);
    }

    /** The value as {@code type}; missing: {@link DecodeException} (a required field). */
    public <T> T req(String name, Class<T> type) {
        Object v = values.get(name);
        if (v == null) {
            throw bad(name, "the value is missing (a field the answer did not show, or a profile that hides it)");
        }
        return as(name, v, type);
    }

    /** The value as {@code type}, null when the field is absent (an optional field). */
    public <T> T opt(String name, Class<T> type) {
        Object v = values.get(name);
        return v == null ? null : as(name, v, type);
    }

    private <T> T as(String name, Object v, Class<T> type) {
        if (!type.isInstance(v)) {
            throw bad(
                    name,
                    "expected " + type.getSimpleName() + ", got " + v.getClass().getSimpleName() + " " + v);
        }
        return type.cast(v);
    }

    /** Returns required string field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public String str(String name) {
        return req(name, String.class);
    }

    /** Returns required 32-bit integer field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public int int32(String name) {
        return req(name, Integer.class);
    }

    /** Returns required 64-bit integer field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public long int64(String name) {
        return req(name, Long.class);
    }

    /** Returns required boolean field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public boolean bool(String name) {
        return req(name, Boolean.class);
    }

    /** Returns required 64-bit float field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public double float64(String name) {
        return req(name, Double.class);
    }

    /** Returns required arbitrary-precision integer field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public BigInteger bigint(String name) {
        return req(name, BigInteger.class);
    }

    /** Returns required exact decimal field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public BigDecimal decimal(String name) {
        return req(name, BigDecimal.class);
    }

    /** Returns required calendar date field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public LocalDate date(String name) {
        return req(name, LocalDate.class);
    }

    /** Returns required UTC timestamp field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public Instant timestamp(String name) {
        return req(name, Instant.class);
    }

    /** Returns required byte-array field {@code name}; throws {@link DecodeException} if missing or of another type. */
    public byte[] bytes(String name) {
        return req(name, byte[].class);
    }

    /** A reference; its target type is the caller's (checked by the schema, not at run time). */
    @SuppressWarnings("unchecked")
    public <T> Ref<T> ref(String name) {
        return (Ref<T>) req(name, Ref.class);
    }

    /** Returns optional reference field {@code name}, or {@code null} when absent. */
    @SuppressWarnings("unchecked")
    public <T> Ref<T> optRef(String name) {
        return (Ref<T>) opt(name, Ref.class);
    }

    /** A child listing of a tree read ({@link Children}). */
    @SuppressWarnings("unchecked")
    public <T> Children<T> list(String name) {
        return (Children<T>) req(name, Children.class);
    }
}
