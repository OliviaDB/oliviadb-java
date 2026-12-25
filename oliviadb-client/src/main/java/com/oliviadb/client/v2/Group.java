// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Optional;

/**
 * One group of {@code V2Db.groupBy}.
 *
 * @param <R> the read type
 * @param <S> the type of the sum; {@code Void} without one
 */
public final class Group<R, S> {
    private final JsonNode key;
    private final long count;
    private final S sum;

    Group(JsonNode key, long count, S sum) {
        this.key = key;
        this.count = count;
        this.sum = sum;
    }

    /**
     * The group's value of a key it was made by.
     *
     * @param field the key
     * @param <T> the key's type
     * @return the value; empty for the items with no value
     */
    public <T> Optional<T> key(GroupField<R, T> field) {
        JsonNode v = key.get(field.name());
        if (v == null) {
            throw new WireException(field.name() + " is not a key of this group");
        }
        return v.isNull() ? Optional.empty() : Optional.of(field.codec().decode(v));
    }

    /**
     * How many items the group has.
     *
     * @return the count
     */
    public long count() {
        return count;
    }

    /**
     * The exact sum of the field given.
     *
     * @return the sum; empty without a field, or when no item of the group has a value
     */
    public Optional<S> sum() {
        return Optional.ofNullable(sum);
    }
}
