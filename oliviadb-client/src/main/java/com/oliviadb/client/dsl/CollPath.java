// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * The nodes of one type under one parent, or an aggregate's roots (a generated record per node
 * type).
 *
 * @param <M> the model
 * @param <N> what an insert takes (the type's {@code New})
 */
public interface CollPath<M, N> {
    Path path();

    ModelType<M> type();
}
