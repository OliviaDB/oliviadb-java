// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;

/** A readable numeric field that a generated patch can add to. */
public record AddedField<M, T extends Number>(String name, FieldType<T> type) {
    /** Validates that {@code name} and {@code type} are non-null. */
    public AddedField {
        Objects.requireNonNull(name);
        Objects.requireNonNull(type);
    }

    @SuppressWarnings("unchecked")
    T decode(JsonNode value) {
        return value.isMissingNode() ? null : (T) type.conv().apply(value);
    }
}
