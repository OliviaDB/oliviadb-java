// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/**
 * One group of a listing's {@code groupBy} (native-protocol.md 4.7; OliviaDB/oliviadb#324).
 *
 * @param key each grouped key's name to its value (a JSON null where the nodes have none; {@code year},
 *     {@code month} and {@code day} keys are the first day as a date)
 * @param count the nodes of the group
 * @param sum the exact sum of the summed field, or null without one or when no node of the group has a value
 * @param <S> the sum's type
 */
public record Group<S>(Map<String, JsonNode> key, long count, S sum) {
    /**
     * The key {@code year(field)}: the field's value cut to the first day of its year.
     *
     * @param field a date or timestamp field
     * @return the key for {@code groupBy}
     */
    public static String year(OrderedField<?, ?> field) {
        return "year(" + field.name() + ")";
    }

    /**
     * The key {@code month(field)}.
     *
     * @param field a date or timestamp field
     * @return the key for {@code groupBy}
     */
    public static String month(OrderedField<?, ?> field) {
        return "month(" + field.name() + ")";
    }

    /**
     * The key {@code day(field)}.
     *
     * @param field a date or timestamp field
     * @return the key for {@code groupBy}
     */
    public static String day(OrderedField<?, ?> field) {
        return "day(" + field.name() + ")";
    }
}
