// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.function.Function;

/** How the {@link Txn} of a version 2 handle reads a node with its version. */
public interface TxnReader {
    /**
     * The node the keys name and the version it was read at.
     *
     * @param read the generated read
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node and its version
     */
    <T> Versioned<T> getVersioned(Function<JsonNode, T> read, NodeKey... keys);
}
