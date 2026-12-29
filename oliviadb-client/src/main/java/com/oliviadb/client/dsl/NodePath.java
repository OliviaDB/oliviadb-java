// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A path to one node of a type (a generated record per node type).
 *
 * @param <M> the model
 */
public interface NodePath<M> {
    /** Returns the encoded path of this node. */
    Path path();

    /** Returns the {@link ModelType} metadata describing this node. */
    ModelType<M> type();
}
