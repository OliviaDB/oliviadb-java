// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A value bound by {@link Txn#updateAs}: a later {@link Txn#insertBound} uses it as a key part, and the
 * answer holds it.
 *
 * @param name the name the value is bound to
 * @param op the place of the update among the operations
 * @param field the field's wire name
 */
public record BoundValue(String name, int op, String field) {
    /**
     * The new value of the field, as the server sent it.
     *
     * @param written the answer of the transaction
     * @return the value, or null when the answer has none
     */
    public JsonNode valueIn(Written written) {
        JsonNode values = written.results().get(op).values();
        return values == null ? null : values.get(field);
    }
}
