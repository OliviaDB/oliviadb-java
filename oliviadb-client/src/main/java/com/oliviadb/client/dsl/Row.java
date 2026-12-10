// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.AbstractMap;
import java.util.List;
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

    public String str(String name) {
        return req(name, String.class);
    }

    public int int32(String name) {
        return req(name, Integer.class);
    }

    public long int64(String name) {
        return req(name, Long.class);
    }

    public boolean bool(String name) {
        return req(name, Boolean.class);
    }

    public double float64(String name) {
        return req(name, Double.class);
    }

    public BigInteger bigint(String name) {
        return req(name, BigInteger.class);
    }

    public BigDecimal decimal(String name) {
        return req(name, BigDecimal.class);
    }

    public LocalDate date(String name) {
        return req(name, LocalDate.class);
    }

    public Instant timestamp(String name) {
        return req(name, Instant.class);
    }

    public byte[] bytes(String name) {
        return req(name, byte[].class);
    }

    /** A reference; its target type is the caller's (checked by the schema, not at run time). */
    @SuppressWarnings("unchecked")
    public <T> Ref<T> ref(String name) {
        return (Ref<T>) req(name, Ref.class);
    }

    @SuppressWarnings("unchecked")
    public <T> Ref<T> optRef(String name) {
        return (Ref<T>) opt(name, Ref.class);
    }

    /** A child listing of a tree read ({@link Children}). */
    @SuppressWarnings("unchecked")
    public <T> List<T> list(String name) {
        return (List<T>) req(name, List.class);
    }
}
