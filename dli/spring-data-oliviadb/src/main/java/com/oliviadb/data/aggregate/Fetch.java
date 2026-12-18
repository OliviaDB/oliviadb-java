// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import org.springframework.util.Assert;

/**
 * What a root read brings with it, like the entity graph of a JPA repository: the root alone
 * ({@link #root()}, the default of {@code findById}), or the root with its subtree in one
 * round trip ({@link #tree()}, {@link #tree(int)}), for the child collections the profile grants.
 * A collection that was not read is a {@link com.oliviadb.client.dsl.Children} that says so
 * ({@code Children.isRead(list)} is false), not one that looks empty by accident. A read with a
 * tree is a read of one node (OliviaDB/oliviadb#327); the tree read of a whole listing is the
 * server's, one node at a time.
 */
public final class Fetch {
    private static final Fetch ROOT = new Fetch(false, 0);
    private static final Fetch TREE = new Fetch(true, 0);

    private final boolean tree;
    private final int each;

    private Fetch(boolean tree, int each) {
        this.tree = tree;
        this.each = each;
    }

    /** The root only; its child collections are not read. */
    public static Fetch root() {
        return ROOT;
    }

    /** The root with its whole subtree, as far as the server's tree read allows (a cut is visible in {@code Children.isCut}). */
    public static Fetch tree() {
        return TREE;
    }

    /** The root with its subtree, at most {@code n} children of each kind (the rest is a cut: {@code Children.next}). */
    public static Fetch tree(int n) {
        Assert.isTrue(n > 0, "the number of children per collection must be positive");
        return new Fetch(true, n);
    }

    boolean isTree() {
        return tree;
    }

    int each() {
        return each;
    }
}
