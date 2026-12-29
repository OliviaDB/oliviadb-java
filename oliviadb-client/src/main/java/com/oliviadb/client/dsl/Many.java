// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A lookup through an index that is not unique: every node found.
 *
 * @param <R> the model of the root
 * @param index the index
 * @param key the key parts, encoded and joined
 * @param root the root's table
 */
public record Many<R>(String index, String key, ModelType<R> root) {
    /** Creates a non-unique secondary-index lookup descriptor for {@code index}, root {@code root}, and key {@code parts}. */
    public static <R> Many<R> of(String index, ModelType<R> root, Object... parts) {
        return new Many<>(index, Path.levelOf(parts), root);
    }
}
