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
     * @param cause true for the node the server named as the cause of the refusal ({@code op_index} of
     *     the problem, spec native-protocol.md 4.11): the other nodes of its transaction failed with it
     */
    public record Item(boolean inserted, boolean sent, RuntimeException error, boolean cause) {
        /** An outcome that names no cause. */
        public Item(boolean inserted, boolean sent, RuntimeException error) {
            this(inserted, sent, error, false);
        }
    }

    /** The positions, in the nodes given, of the nodes the server named as the cause of a refusal. */
    public List<Integer> causes() {
        List<Integer> out = new java.util.ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).cause()) {
                out.add(i);
            }
        }
        return List.copyOf(out);
    }

    /** How many nodes were inserted. */
    public long inserted() {
        return items.stream().filter(Item::inserted).count();
    }

    /** Whether every node was inserted. */
    public boolean allInserted() {
        return items.stream().allMatch(Item::inserted);
    }
}
