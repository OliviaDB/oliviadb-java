// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.RandomAccess;
import java.util.Spliterator;
import java.util.Spliterators;

/**
 * A {@code @Child} collection of an aggregate read from the database: its segments are read
 * when first asked for, from the same database record as the parent and in the same unit of
 * work. Iterating reads one segment per step (so a nested loop reads each level as it goes,
 * with no call beyond one per segment and one per collection end); {@code size}, {@code get}
 * and changes read the rest first. Changing the list (or giving the aggregate another list)
 * is saved with the aggregate.
 */
final class LazyChildList<E> extends AbstractList<E> implements RandomAccess {
    final Session session;
    final Session.Node parent;
    final String property;
    private final OliviaDbPersistentEntity<E> entity;
    private final Session.Children state;
    private final List<E> items = new ArrayList<>();
    private boolean touched;

    LazyChildList(Session session, Session.Node parent, String property, OliviaDbPersistentEntity<E> entity) {
        this.session = session;
        this.parent = parent;
        this.property = property;
        this.entity = entity;
        this.state = parent.children(property);
        // Occurrences already known (read by another list over the same parent) come first.
        for (Session.Node n : state.nodes) {
            items.add(session.t.materialize(session, n, entity));
        }
    }

    /** Whether anything was read or asked for (an untouched list is unchanged by definition). */
    boolean touched() {
        return touched;
    }

    private boolean fetch() {
        touched = true;
        if (modCount == 0 && items.size() < state.nodes.size()) {
            // Read meanwhile by another list over the same parent.
            items.add(session.t.materialize(session, state.nodes.get(items.size()), entity));
            return true;
        }
        if (state.complete) {
            return false;
        }
        if (state.cursor == null) {
            state.cursor = new Session.ChildCursor(parent, entity, state);
        }
        Session.Node n;
        try {
            n = session.next(state.cursor);
        } catch (RuntimeException e) {
            throw session.t.translate(e);
        }
        if (n == null) {
            state.complete = true;
            state.cursor = null;
            return false;
        }
        state.nodes.add(n);
        items.add(session.t.materialize(session, n, entity));
        return true;
    }

    private void loadAll() {
        while (fetch()) {
            // read on
        }
        touched = true;
    }

    @Override
    public Iterator<E> iterator() {
        touched = true;
        return new Iterator<>() {
            int i;

            @Override
            public boolean hasNext() {
                return i < items.size() || fetch();
            }

            @Override
            public E next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                return items.get(i++);
            }
        };
    }

    @Override
    public Spliterator<E> spliterator() {
        return Spliterators.spliteratorUnknownSize(iterator(), Spliterator.ORDERED);
    }

    @Override
    public E get(int i) {
        while (i >= items.size() && fetch()) {
            // read up to i
        }
        touched = true;
        return items.get(i);
    }

    @Override
    public int size() {
        loadAll();
        return items.size();
    }

    @Override
    public boolean isEmpty() {
        touched = true;
        return items.isEmpty() && !fetch();
    }

    @Override
    public E set(int i, E e) {
        loadAll();
        modCount++;
        return items.set(i, e);
    }

    @Override
    public void add(int i, E e) {
        loadAll();
        modCount++;
        items.add(i, e);
    }

    @Override
    public E remove(int i) {
        loadAll();
        modCount++;
        return items.remove(i);
    }

    @Override
    public boolean equals(Object o) {
        loadAll();
        return items.equals(o instanceof LazyChildList<?> l ? copy(l) : o);
    }

    private static List<?> copy(LazyChildList<?> l) {
        l.loadAll();
        return l.items;
    }

    @Override
    public int hashCode() {
        loadAll();
        return items.hashCode();
    }

    @Override
    public String toString() {
        return touched && state.complete
                ? items.toString()
                : "[" + entity.segmentName() + " under " + parent.describe() + (state.complete ? "" : ", not read yet")
                        + "]";
    }
}
