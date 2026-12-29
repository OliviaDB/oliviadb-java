// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The JSON form of a type on the wire.
 *
 * @param <T> the Java type
 */
public interface Codec<T> {
    /** Schema type name reported in {@link WireException} diagnostics. */
    String name();

    /** Decodes a wire JSON node into a Java value; throws {@link WireException} if invalid. */
    T decode(JsonNode v);

    /** Encodes a Java value into its canonical wire JSON representation. */
    JsonNode encode(T t);
}
