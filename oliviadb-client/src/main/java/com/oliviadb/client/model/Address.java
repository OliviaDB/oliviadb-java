// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.List;
import java.util.Objects;

/**
 * The whole chain of types and keys from the root: {@code db.ref(Customer.class, "C1").child(Order.class, "o-1")}.
 *
 * @param <T> the node's class
 */
public final class Address<T> implements At<T> {
    final EntityDb db;
    final Info info;
    final List<Object> keys;
    final Address<?> parent;
    /**
     * Which of the nodes with this key (a child that is not {@code unique}, or has no key), as the server's paths write
     * it after {@code ~}; null where the key alone names the node.
     */
    final String twin;

    final String path;

    Address(EntityDb db, Info info, List<Object> keys, Address<?> parent) {
        this(db, info, keys, parent, null);
    }

    Address(EntityDb db, Info info, List<Object> keys, Address<?> parent, String twin) {
        this.db = db;
        this.twin = twin;
        this.info = info.node();
        this.keys = List.copyOf(keys);
        this.parent = parent;
        if (this.keys.stream().anyMatch(k -> Codecs.part(k).isEmpty())) {
            throw com.oliviadb.client.internal.Refusals.emptyKey(info.name);
        }
        String level = level();
        // A node without a key that is not inserted yet has no level of its own.
        String own = level.isEmpty() ? info.name : info.name + "/" + level;
        this.path = parent == null ? own : parent.path + "/" + own;
    }

    /** The address of a child of this node. */
    public <C> Address<C> child(Class<C> type, Object... key) {
        Info child = db.info(type);
        if (child.parent != info.base) {
            throw new IllegalArgumentException(type.getSimpleName() + " is not a child of " + info.cls.getSimpleName());
        }
        return new Address<>(db, child, child.keyValues(key), this);
    }

    /** This node's level of a path: its key, and which of the nodes with that key. */
    private String level() {
        return Codecs.keyText(keys) + (twin == null ? "" : "~" + twin);
    }

    /** The keys alone, level by level, as a stored reference holds them. */
    String keyLevels() {
        String own = level();
        return parent == null ? own : parent.keyLevels() + "/" + own;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Address<?> a && a.path.equals(path);
    }

    @Override
    public int hashCode() {
        return Objects.hash("address", path);
    }

    @Override
    public String toString() {
        return path;
    }
}
