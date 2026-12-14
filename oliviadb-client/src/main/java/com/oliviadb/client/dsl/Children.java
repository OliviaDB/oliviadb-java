// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.AbstractList;
import java.util.List;

/**
 * The list of one kind of children in a model that was read with its subtree. A model read without
 * {@code tree()} has the shared empty {@link #notRead} list there, so that the children of a model
 * are never null; {@link #isRead} tells the two apart, and equality of the model does not depend on
 * it. A listing that {@code each(n)} cut carries the position to continue from ({@link #next}), as
 * a {@link Page} ({@link #page}).
 *
 * @param <T> the child model
 */
public final class Children<T> extends AbstractList<T> {
    /** */
    private static final Children<Object> NOT_READ = new Children<>(List.of(), null, 0, false);

    /** The shared empty list of a model that was read without its subtree. */
    @SuppressWarnings("unchecked")
    public static <T> Children<T> notRead() {
        return (Children<T>) NOT_READ;
    }

    private final List<T> items;
    private final String next;
    private final long version;
    private final boolean read;

    Children(List<T> items, String next, long version, boolean read) {
        this.items = items;
        this.next = next;
        this.version = version;
        this.read = read;
    }

    /** The children of a tree read of the given version; {@code next} is null for a listing that was not cut. */
    static <T> Children<T> read(List<T> items, String next, long version) {
        return new Children<>(List.copyOf(items), next, version, true);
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

    /** Whether the model was read with its subtree (an empty list may be a listing with no children). */
    public boolean isRead() {
        return read;
    }

    /** The position after the last child when {@code each} cut the listing, else null: give it to {@code afterNext}. */
    public String next() {
        return next;
    }

    /** These children as a page of their listing (its {@code next} is null for a listing that was not cut). */
    public Page<T> page() {
        return new Page<>(this, next, version);
    }

    /** Whether the model was read with its subtree (an empty list may be a listing with no children). */
    public static boolean isRead(List<?> children) {
        return !(children instanceof Children<?> c) || c.read;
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
