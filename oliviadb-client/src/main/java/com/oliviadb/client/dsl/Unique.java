// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A lookup through a {@code unique} index: the record's root, or none.
 *
 * @param <R> the model of the root
 * @param index the index
 * @param key the key parts, encoded and joined
 * @param root the root's table
 */
public record Unique<R>(String index, String key, ModelType<R> root) {
    /** Creates a unique secondary-index lookup descriptor for {@code index}, root {@code root}, and key {@code parts}. */
    public static <R> Unique<R> of(String index, ModelType<R> root, Object... parts) {
        return new Unique<>(index, Path.levelOf(parts), root);
    }
}
