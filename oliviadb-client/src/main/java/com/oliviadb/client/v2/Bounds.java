// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;

/** The text of the {@code from} and {@code to} bounds of a listing, for generated code. */
public final class Bounds {
    private Bounds() {}

    /**
     * The leading key parts that are given, in the order of {@code names}.
     *
     * @param wire the parts given, by wire name
     * @param names the key's part names, in order
     * @return the bound
     */
    public static String key(JsonNode wire, String... names) {
        var parts = new ArrayList<String>();
        for (int i = 0; i < names.length; i++) {
            JsonNode x = wire.get(names[i]);
            if (x == null || x.isNull()) {
                for (int j = i + 1; j < names.length; j++) {
                    if (wire.hasNonNull(names[j])) {
                        throw new WireException("a bound names the leading parts of the key: " + names[j]
                                + " is given without " + names[i]);
                    }
                }
                break;
            }
            parts.add(value(x));
        }
        if (parts.isEmpty()) {
            throw new WireException("a bound names at least the first part of the key");
        }
        return String.join(",", parts);
    }

    /**
     * The text of one key or index part, from its wire value.
     *
     * @param wire the value
     * @return the text
     */
    public static String value(JsonNode wire) {
        return KeyText.encodePart(wire.isTextual() ? wire.textValue() : wire.asText());
    }
}
