// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.List;

/**
 * The outcomes of {@link Db#insertMany}, in the order of the nodes given.
 *
 * @param items one outcome per node
 */
public record InsertedMany(List<Item> items) {
    /**
     * What happened to one node.
     *
     * @param inserted true when it was inserted (committed with its chunk)
     * @param sent false when an earlier chunk failed and the insert was in order: nothing was sent
     * @param error why its chunk failed: nothing of the chunk was applied, unless the error is an
     *     {@link com.oliviadb.client.OliviaDbException.OutcomeUnknownException} (read before you
     *     write again); null when inserted or not sent
     */
    public record Item(boolean inserted, boolean sent, RuntimeException error) {}

    /** How many nodes were inserted. */
    public long inserted() {
        return items.stream().filter(Item::inserted).count();
    }

    /** Whether every node was inserted. */
    public boolean allInserted() {
        return items.stream().allMatch(Item::inserted);
    }
}
