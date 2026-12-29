// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The children of one type that a fetch gave. Iterating one that was not fetched throws {@link NotLoadedException}; one
 * that the fetch cut goes on with pages at the same version. Changing it in memory changes nothing on the server.
 *
 * @param <T> the children's class
 */
public final class Children<T> implements Iterable<T> {
    private final Supplier<Iterator<T>> source;
    /** The items the fetch gave. */
    private final List<T> first;

    Children(List<T> first, Supplier<Iterator<T>> source) {
        this.first = first;
        this.source = source;
    }

    boolean loaded() {
        return source != null;
    }

    List<T> first() {
        return first;
    }

    static <T> Children<T> notLoaded() {
        return new Children<>(List.of(), null);
    }

    @Override
    public Iterator<T> iterator() {
        if (source == null) {
            throw new NotLoadedException("these children were not fetched: get(address, Parent_.CHILDREN)");
        }
        return source.get();
    }

    /** Returns a sequential stream over the loaded child entities; throws {@link NotLoadedException} if not fetched. */
    public Stream<T> stream() {
        Iterator<T> items = iterator();
        return StreamSupport.stream(
                java.util.Spliterators.spliteratorUnknownSize(items, java.util.Spliterator.ORDERED), false);
    }
}
