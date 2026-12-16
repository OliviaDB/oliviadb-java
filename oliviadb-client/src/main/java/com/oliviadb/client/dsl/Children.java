// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.AbstractList;
import java.util.List;

/**
 * The list of one kind of children in a model that was read with its subtree. A model read without
 * {@code tree()} has the shared empty {@link #notRead} list there, so that the children of a model
 * are never null; {@link #isRead} tells the two apart, and equality of the model does not depend on
 * it. A tree read that the server cut (a listing {@code each(n)} stopped, or the 1000 nodes of a
 * tree) is not complete: its lists hold only what was read, so {@link #isRead} is false for them
 * and {@link #isCut} is true, as {@code is_tree} is false in the other clients (an empty list of a
 * cut tree is not "no children"). A listing that {@code each(n)} cut carries the position to continue from ({@link #next}), as
 * a {@link Page} ({@link #page}).
 *
 * @param <T> the child model
 */
public final class Children<T> extends AbstractList<T> {
    /** */
    private static final Children<Object> NOT_READ = new Children<>(List.of(), null, 0, false, false);

    /** The shared empty list of a model that was read without its subtree. */
    @SuppressWarnings("unchecked")
    public static <T> Children<T> notRead() {
        return (Children<T>) NOT_READ;
    }

    private final List<T> items;
    private final String next;
    private final long version;
    private final boolean read;
    private final boolean cut;

    Children(List<T> items, String next, long version, boolean read, boolean cut) {
        this.cut = cut;
        this.items = items;
        this.next = next;
        this.version = version;
        this.read = read;
    }

    /** The children of a tree read of the given version; {@code next} is null for a listing that was not cut. */
    static <T> Children<T> read(List<T> items, String next, long version) {
        return read(items, next, version, next != null);
    }

    /** As above; {@code cut} is true when the tree read was cut anywhere (the answer's {@code next} is not empty). */
    static <T> Children<T> read(List<T> items, String next, long version, boolean cut) {
        return new Children<>(List.copyOf(items), next, version, true, cut);
    }

    @Override
    public T get(int i) {
        return items.get(i);
    }

    @Override
    public int size() {
        return items.size();
    }

    /**
     * Children built locally, as a model that was read with its subtree has them: {@link #isRead}
     * is true, there is no position to continue from.
     */
    public static <T> Children<T> of(List<T> items) {
        return read(items, null, 0);
    }

    /**
     * Whether the model was read with its whole subtree (an empty list may be a listing with no
     * children): false when it was read without {@code tree()}, and also when the server cut the
     * tree, see {@link #isCut}.
     */
    public boolean isRead() {
        return read && !cut;
    }

    /**
     * Whether the model was read with {@code tree()} but the server cut the tree (a listing
     * {@code each(n)} stopped, or the 1000 nodes of a tree): the list holds only what was read, and
     * {@link #next} says where its listing goes on ("" for a listing the cut stopped before its first node).
     */
    public boolean isCut() {
        return read && cut;
    }

    /** The position after the last child when {@code each} cut the listing, else null: give it to {@code afterNext}. */
    public String next() {
        return next;
    }

    /** These children as a page of their listing (its {@code next} is null for a listing that was not cut). */
    public Page<T> page() {
        return new Page<>(this, next, version);
    }

    /** Whether the model was read with its whole subtree (see {@link #isRead()}); true for a list that is not a {@code Children}. */
    public static boolean isRead(List<?> children) {
        return !(children instanceof Children<?> c) || c.isRead();
    }

    /** Whether the tree read that made the list was cut (see {@link #isCut()}). */
    public static boolean isCut(List<?> children) {
        return children instanceof Children<?> c && c.isCut();
    }

    /** The position after the last child when {@code each} cut the listing, else null: give it to {@code afterNext}. */
    public static String next(List<?> children) {
        return children instanceof Children<?> c ? c.next : null;
    }

    /** The children as a page of their listing (its {@code next} is null for a listing that was not cut). */
    public static <T> Page<T> page(List<T> children) {
        long v = children instanceof Children<?> c ? c.version : 0;
        return new Page<>(children, next(children), v);
    }
}
