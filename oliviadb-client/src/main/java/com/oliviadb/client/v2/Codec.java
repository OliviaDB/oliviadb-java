// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The JSON form of a type on the wire.
 *
 * @param <T> the Java type
 */
public interface Codec<T> {
    String name();

    T decode(JsonNode v);

    JsonNode encode(T t);
}
