// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.OliviaDbException;
import java.util.List;

/**
 * The answer of {@link Db#getAll}: one item per path asked, in that order, all read at {@code
 * version} ({@code POST /v1/aggregates:batchGet}, spec {@code native-protocol.md} 4.4).
 *
 * @param <M> the model type
 * @param items one per path, in the order asked
 * @param version the snapshot every item was read at
 */
public record Batch<M>(List<Item<M>> items, long version) {
    /**
     * One path of the batch: the node, or the error of that path's own read.
     *
     * @param <M> the model type
     * @param path the path as the server answered it
     * @param node the node, or null when the path failed
     * @param error {@code ForbiddenException}, {@code NotFoundException}... as the single read
     *     would throw it; null when the node was read
     */
    public record Item<M>(String path, M node, OliviaDbException error) {
        /** Returns {@code true} when reading this path succeeded ({@code error == null}). */
        public boolean ok() {
            return error == null;
        }
    }

    /** The nodes that were read, in order; the paths that failed are left out. */
    public List<M> found() {
        return items.stream().filter(Item::ok).map(Item::node).toList();
    }
}
