// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.util.ArrayList;
import java.util.List;

/**
 * The keys of a node's levels, root first, for a write: {@code Keys.of(customer, account)}. {@code K} is the type of
 * the last key, the node written; the write calls ask it for the grant ({@link CanDelete} and its siblings).
 *
 * @param <K> the type of the last key
 */
public final class Keys<K extends NodeKey> {
    private final List<NodeKey> list;

    private Keys(List<NodeKey> list) {
        this.list = list;
    }

    /**
     * The keys, root first.
     *
     * @return the keys
     */
    public List<NodeKey> list() {
        return list;
    }

    /**
     * The node of a root type.
     *
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(K last) {
        return new Keys<>(List.of(last));
    }

    /**
     * The node of the last key, 1 level down.
     *
     * @param a1 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(NodeKey a1, K last) {
        return new Keys<>(List.of(a1, last));
    }

    /**
     * The node of the last key, 2 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(NodeKey a1, NodeKey a2, K last) {
        return new Keys<>(List.of(a1, a2, last));
    }

    /**
     * The node of the last key, 3 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param a3 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(NodeKey a1, NodeKey a2, NodeKey a3, K last) {
        return new Keys<>(List.of(a1, a2, a3, last));
    }

    /**
     * The node of the last key, 4 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param a3 a level above, root first
     * @param a4 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(NodeKey a1, NodeKey a2, NodeKey a3, NodeKey a4, K last) {
        return new Keys<>(List.of(a1, a2, a3, a4, last));
    }

    /**
     * The node of the last key, 5 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param a3 a level above, root first
     * @param a4 a level above, root first
     * @param a5 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(NodeKey a1, NodeKey a2, NodeKey a3, NodeKey a4, NodeKey a5, K last) {
        return new Keys<>(List.of(a1, a2, a3, a4, a5, last));
    }

    /**
     * The node of the last key, 6 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param a3 a level above, root first
     * @param a4 a level above, root first
     * @param a5 a level above, root first
     * @param a6 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(
            NodeKey a1, NodeKey a2, NodeKey a3, NodeKey a4, NodeKey a5, NodeKey a6, K last) {
        return new Keys<>(List.of(a1, a2, a3, a4, a5, a6, last));
    }

    /**
     * The node of the last key, 7 levels down.
     *
     * @param a1 a level above, root first
     * @param a2 a level above, root first
     * @param a3 a level above, root first
     * @param a4 a level above, root first
     * @param a5 a level above, root first
     * @param a6 a level above, root first
     * @param a7 a level above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> of(
            NodeKey a1, NodeKey a2, NodeKey a3, NodeKey a4, NodeKey a5, NodeKey a6, NodeKey a7, K last) {
        return new Keys<>(List.of(a1, a2, a3, a4, a5, a6, a7, last));
    }

    /**
     * The node of the last key under any number of levels.
     *
     * @param above the keys of the levels above, root first
     * @param last the key of the node written
     * @param <K> its type, which carries what the profile grants
     * @return the keys
     */
    public static <K extends NodeKey> Keys<K> under(List<? extends NodeKey> above, K last) {
        var out = new ArrayList<NodeKey>(above);
        out.add(last);
        return new Keys<>(List.copyOf(out));
    }
}
