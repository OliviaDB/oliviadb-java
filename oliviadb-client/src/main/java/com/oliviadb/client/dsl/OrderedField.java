// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A field of the model {@code M}, of the value type {@code T}, that has an order: a listing's
 * {@code min} and {@code max} take it ({@code db.list(Note.all()).min(Note.Fields.amount())}). The
 * generated code has one per field the profile shows as stored ({@code Note.Fields}); a masked or
 * hidden field has none, and a field without an order (boolean, enum, bytes, reference) has none
 * either (native-protocol.md 4.7). Integer and decimal fields are {@link IntegerField} and {@link
 * DecimalField}, which also have {@code sum}.
 *
 * @param <M> the model of the listed nodes
 * @param <T> the value's type
 */
public class OrderedField<M, T extends Comparable<? super T>> {
    private final String name;
    private final FieldType<?> type;

    /** Generated code calls it with the field's name in the schema and its type. */
    public OrderedField(String name, FieldType<?> type) {
        this.name = name;
        this.type = type;
    }

    /** The field's name in the schema. */
    public String name() {
        return name;
    }

    @SuppressWarnings("unchecked")
    T read(JsonNode value) {
        Object v = type.conv().apply(value);
        if (v == null) {
            throw new DecodeException(
                    "aggregate of " + name + ": the answer has no " + type.text() + " value in " + value);
        }
        return (T) v;
    }
}
