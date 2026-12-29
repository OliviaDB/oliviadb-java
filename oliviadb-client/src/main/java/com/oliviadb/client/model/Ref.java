// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.Objects;

/**
 * A stored reference: a field of an entity that names another node. It compares by address, loads nothing by itself and
 * is read with {@code get(ref)}; a target that is gone is the target's not-found.
 *
 * @param <T> the target's class
 */
public final class Ref<T> implements At<T> {
    final Class<T> target;
    /** The target's keys, level by level, joined by {@code /}. */
    final String keys;

    Ref(Class<T> target, String keys) {
        this.target = target;
        this.keys = keys;
    }

    /** A reference to the node at an address. */
    public static <T> Ref<T> of(Address<T> address) {
        @SuppressWarnings("unchecked")
        Class<T> type = (Class<T>) address.info.base;
        return new Ref<>(type, address.keyLevels());
    }

    /** A reference to an entity that was read or inserted. */
    public static <T> Ref<T> of(T entity) {
        State s = Tracking.get(entity);
        if (s == null) {
            throw new StaleEntityException(
                    "a reference is made from an address or from an entity that was read or inserted");
        }
        @SuppressWarnings("unchecked")
        Address<T> a = (Address<T>) s.address;
        return of(a);
    }

    /**
     * The target's key as text: the levels separated by {@code /} and the parts of one key by {@code ,}; a
     * {@code /}, {@code ,} or space inside a part is percent-encoded.
     */
    public String keys() {
        return keys;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Ref<?> r && r.target == target && r.keys.equals(keys);
    }

    @Override
    public int hashCode() {
        return Objects.hash(target, keys);
    }

    @Override
    public String toString() {
        return "Ref(" + target.getSimpleName() + ", " + keys + ")";
    }
}
