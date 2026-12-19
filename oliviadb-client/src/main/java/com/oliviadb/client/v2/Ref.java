// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A reference to a node of type {@code T}, as the server wrote it.
 *
 * @param <T> the model of the target
 * @param text the reference as text
 */
public record Ref<T>(String text) {
    /**
     * The key parts of the target in order across the levels, decoded (OliviaDB/oliviadb#344); a bad
     * percent escape is a {@link com.oliviadb.client.dsl.DecodeException}.
     */
    public java.util.List<String> key() {
        return new com.oliviadb.client.dsl.Ref<T>(text).keyParts();
    }
}
