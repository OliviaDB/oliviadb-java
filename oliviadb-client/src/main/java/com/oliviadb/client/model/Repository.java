// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The reads of one class. The application's repository class holds or extends one.
 *
 * {@snippet :
 * import com.oliviadb.client.model.Address;
 * import com.oliviadb.client.model.EntityDb;
 * import com.oliviadb.client.model.Repository;
 * import java.util.List;
 * EntityDb db = null;
 * if (db != null) {
 *     Repository<String> repo = db.repository(String.class);
 *     Address<String> addr = db.ref(String.class, "C1");
 *     repo.find(addr);
 *     repo.get(addr);
 *     repo.getAll(List.of(addr));
 * }
 * }
 *
 * @param <T> the class read
 */
public class Repository<T> {
    private final EntityDb db;
    private final Info info;

    protected Repository(EntityDb db, Class<T> type) {
        this.db = db;
        this.info = db.info(type);
    }

    private Address<T> own(At<T> at) {
        Address<T> a = db.resolve(at);
        if (a.info.base != info.base) {
            throw new IllegalArgumentException(
                    "an address of " + a.info.cls.getSimpleName() + ", not of " + info.cls.getSimpleName());
        }
        // A projection reads the node of its class by the same address.
        return a.info == info ? a : new Address<>(db, info, a.keys, a.parent, a.twin);
    }

    /** {@code entity}, which the repository of a case gives only when it is of that case. */
    private <E> E ours(E entity, Address<?> a) {
        if (info.root != null && entity != null && entity.getClass() != info.cls) {
            throw new OtherCaseException(a.path, info.cls.getSimpleName(), db.state(entity).member);
        }
        return entity;
    }

    /** Reads the node at {@code at}, returning empty when absent. */
    @SuppressWarnings("unchecked")
    public final Optional<T> find(At<T> at) {
        Address<T> a = own(at);
        Tx tx = db.current().orElse(null);
        Optional<T> found = tx != null ? tx.find(a) : (Optional<T>) db.read(a, new Field<?, ?>[0]);
        return found.map(e -> ours(e, a));
    }

    /** The node, with the children named, at one version. */
    @SafeVarargs
    @SuppressWarnings("unchecked")
    public final T get(At<T> at, Field<T, ?>... fetch) {
        Address<T> a = own(at);
        Tx tx = db.current().orElse(null);
        if (tx != null) {
            return ours(tx.get(a, fetch), a);
        }
        return ours((T) db.read(a, fetch).orElseThrow(() -> db.missing(a, null)), a);
    }

    /** In their order; more than 100 are several requests, each at its own version. */
    @SuppressWarnings("unchecked")
    public final List<T> getAll(List<? extends At<T>> at) {
        List<Address<?>> addresses = new ArrayList<>(at.size());
        at.forEach(x -> addresses.add(own(x)));
        Tx tx = db.current().orElse(null);
        if (tx != null) {
            @SuppressWarnings("rawtypes")
            List<At<T>> own = (List) addresses;
            return ours(tx.getAll(own), addresses);
        }
        return ours((List<T>) (List<?>) db.getAll(addresses), addresses);
    }

    private List<T> ours(List<T> entities, List<Address<?>> at) {
        for (int i = 0; i < entities.size(); i++) {
            ours(entities.get(i), at.get(i));
        }
        return entities;
    }

    /** Lists root nodes of this type in key order; throws {@link IllegalStateException} inside a transaction (use {@code listUnguarded}). */
    public final Listing<T> list() {
        unguarded("list()", "listUnguarded");
        return new Listing<>(db, info, listed(db, info, null), null);
    }

    /** Lists child nodes of this type under {@code parent} in key order. */
    @SuppressWarnings("unchecked")
    public final Listing<T> list(Object parent) {
        Tx tx = db.current().orElse(null);
        if (tx != null) {
            return tx.list((Class<T>) info.cls, parent);
        }
        return new Listing<>(db, info, listed(db, info, parent), null);
    }

    /** A read a commit cannot depend on keeps its name in a transaction. */
    private void unguarded(String call, String instead) {
        if (db.current().isPresent()) {
            throw new IllegalStateException(info.cls.getSimpleName() + " " + call
                    + " cannot be depended on by a transaction: db.current().orElseThrow()." + instead);
        }
    }

    static Address<?> listed(EntityDb db, Info info, Object parent) {
        Address<?> p = parent == null ? null : db.target(parent);
        if (info.parent != (p == null ? null : p.info.base)) {
            throw new IllegalArgumentException("list of " + info.cls.getSimpleName() + ": "
                    + (info.parent == null ? "it is a root, give no parent" : "give the address of its parent"));
        }
        return p;
    }

    /** Looks up a single node by a one-field unique index matching {@code field = value}. */
    public final <V> Optional<T> findBy(Field<T, V> field, V value) {
        return findBy(List.of(field), List.of(value));
    }

    /** By a unique index, all its parts. */
    @SuppressWarnings("unchecked")
    public final Optional<T> findBy(List<Field<T, ?>> fields, List<?> values) {
        unguarded("findBy", "findByUnguarded");
        return (Optional<T>) Lookup.find(db, info, fields, values, null);
    }

    /** By an index: equal values for all its parts but the last, which {@code from} and {@code to} bound. */
    public final <V> Listing<T> listBy(Field<T, V> field) {
        return listBy(List.of(field), List.of());
    }

    /** Lists nodes through an index matching {@code field = value}. */
    public final <V> Listing<T> listBy(Field<T, V> field, V value) {
        return listBy(List.of(field), List.of(value));
    }

    /** Lists nodes through an index matching {@code fields} against {@code values}. */
    public final Listing<T> listBy(List<Field<T, ?>> fields, List<?> values) {
        unguarded("listBy", "listByUnguarded");
        return new Listing<>(db, info, null, Lookup.index(info, fields, values));
    }
}
