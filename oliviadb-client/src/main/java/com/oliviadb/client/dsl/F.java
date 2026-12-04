// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.function.Function;

/**
 * A field of a model, under the language's name in the table that holds it.
 *
 * @param name the schema's name
 * @param conv the conversion of its JSON value (null: not of the type)
 * @param required every read shows it
 * @param cases a discriminator: per member, its case (null otherwise)
 */
public record F(String name, Function<JsonNode, Object> conv, boolean required, Map<String, CaseType> cases) {
    public static F of(String name, Function<JsonNode, Object> conv, boolean required) {
        return new F(name, conv, required, null);
    }

    /**
     * A case of a variant: its record class, its fields, and how its record is made from them.
     *
     * @param cls the record class of the case
     * @param fields its fields
     * @param make the record from the values by the language's names
     */
    public record CaseType(Class<?> cls, Map<String, F> fields, Function<Map<String, Object>, Object> make) {}
}
