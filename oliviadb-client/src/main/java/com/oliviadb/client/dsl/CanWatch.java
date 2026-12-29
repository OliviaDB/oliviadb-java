// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A path whose changes the profile lets watch (generated per {@code watch} grant).
 *
 * @param <C> what a change's node is (the sealed interface the watched type's and the types
 *     under it's models implement)
 */
public interface CanWatch<C> {
    /** Returns the encoded watch path prefix or pattern. */
    Path path();

    /** The types a change may be of, by type name. */
    Map<String, ModelType<? extends C>> watchTypes();

    /**
     * How the sides of a change are read, by type name; the runtime uses it. By default, by the models of
     * {@link #watchTypes}; a watch of API 2 ({@code com.oliviadb.client.v2.Watches}) reads with its read types.
     */
    default Map<String, Decoder<? extends C>> watchDecoders() {
        var out = new java.util.LinkedHashMap<String, Decoder<? extends C>>();
        watchTypes().forEach((type, m) -> out.put(type, m::decode));
        return out;
    }

    /** How one side of a change is read from its node form. */
    @FunctionalInterface
    interface Decoder<C> {
        /**
         * Reads the node.
         *
         * @param node the node form
         * @param layouts the writer layouts' fields by layout id, or null
         * @return what was read
         */
        C decode(JsonNode node, Function<String, List<ModelType.Numbered>> layouts);
    }
}
