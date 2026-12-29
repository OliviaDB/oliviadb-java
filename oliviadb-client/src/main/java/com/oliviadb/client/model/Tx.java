// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.v2.Version;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One run of a transaction's work: what it read is what the commit depends on. Read first, then write; a read after the
 * first queued write raises {@link ReadAfterWriteException}.
 *
 * {@snippet :
 * import com.oliviadb.client.model.Address;
 * import com.oliviadb.client.model.EntityDb;
 * import com.oliviadb.client.model.Receipt;
 * import com.oliviadb.client.model.TxnOptions;
 * EntityDb db = null;
 * if (db != null) {
 *     Address<Object> addr = db.ref(Object.class, "A1");
 *     Receipt<Object> r = db.runTxn(
 *             TxnOptions.key("deposit:A1:10"),
 *             tx -> {
 *                 Object cur = tx.get(addr);
 *                 return tx.save(cur);
 *             });
 *     System.out.println(r.outcome() + " " + r.replayed());
 * }
 * }
 */
public final class Tx {
    private static final int BATCH = 100;

    /**
     * What the commit depends on at one address.
     *
     * @param node the node as read, null when it was not there
     * @param subtree also everything under it
     */
    private record Dependency(Address<?> address, String since, JsonNode node, boolean subtree) {}

    /** The first answer of a point read. */
    private record Read(Object entity, JsonNode node, String version) {}

    final EntityDb db;
    /** Ended by its holder ({@code begin}), not by a {@code runTxn}. */
    private final boolean held;

    private final Map<String, Read> reads = new HashMap<>();
    private final Map<String, Dependency> dependencies = new LinkedHashMap<>();
    private final List<Op> writes = new ArrayList<>();
    /** The guards of the caller's {@code ifVersion}. */
    private final List<Op> given = new ArrayList<>();

    private final List<Runnable> quiet = new ArrayList<>();
    private final Set<String> saved = new HashSet<>();
    private final List<Object> objects = new ArrayList<>();
    private boolean queued;
    private boolean done;

    Tx(EntityDb db, boolean held) {
        this.db = db;
        this.held = held;
    }

    void built(Object entity) {
        objects.add(entity);
    }

    private void open() {
        if (done) {
            throw new IllegalStateException("this transaction has ended");
        }
    }

    void mayRead() {
        open();
        if (queued) {
            throw new ReadAfterWriteException("a transaction reads first and then writes");
        }
    }

    // ---- reads ----

    /** Returns the {@link Address} of a root node of {@code type} with key parts {@code key}. */
    public <T> Address<T> ref(Class<T> type, Object... key) {
        return db.ref(type, key);
    }

    /** Reads the paths not yet read in this run by {@code batchGet}. */
    private void points(List<Address<?>> addresses) {
        Map<String, Address<?>> wanted = new LinkedHashMap<>();
        for (Address<?> a : addresses) {
            chain(a, wanted);
        }
        List<Address<?>> ask = List.copyOf(wanted.values());
        for (int from = 0; from < ask.size(); from += BATCH) {
            List<Address<?>> chunk = ask.subList(from, Math.min(from + BATCH, ask.size()));
            String[] version = new String[1];
            List<JsonNode> results = db.batch(chunk.stream().map(a -> a.path).toList(), version);
            for (int i = 0; i < chunk.size(); i++) {
                Address<?> a = chunk.get(i);
                JsonNode r = results.get(i);
                JsonNode node = r.path("status").asInt() == 404 ? null : r.path("node");
                // A present ancestor asked for along the way is not a read of the work.
                Object entity =
                        node == null || !addresses.contains(a) ? null : db.build(a.info, a, node, version[0], this);
                reads.put(a.path, new Read(entity, node, version[0]));
            }
        }
    }

    /** The address and the ancestors nothing is known of yet, the highest first. */
    private void chain(Address<?> a, Map<String, Address<?>> wanted) {
        if (a.parent != null) {
            chain(a.parent, wanted);
        }
        Read r = reads.get(a.path);
        if (r == null) {
            wanted.put(a.path, a);
        }
    }

    /** The read of an address, built even if it was first seen as an ancestor. */
    private Read read(Address<?> a) {
        Read r = reads.get(a.path);
        if (r.node() != null
                && (r.entity() == null
                        || r.entity().getClass() != a.info.cls
                                && !a.info.isCase(r.entity().getClass()))) {
            r = new Read(db.build(a.info, a, r.node(), r.version(), this), r.node(), r.version());
            reads.put(a.path, r);
        }
        return r;
    }

    /** The node as read, or the highest node of its chain that was not there. */
    private void depend(Address<?> a) {
        Read r = reads.get(a.path);
        if (r.node() != null) {
            dependencies.putIfAbsent(a.path, new Dependency(a, r.version(), r.node(), false));
            db.state(r.entity()).guarded = true;
            return;
        }
        Address<?> highest = a;
        for (Address<?> p = a.parent; p != null; p = p.parent) {
            Read up = reads.get(p.path);
            if (up != null && up.node() == null) {
                highest = p;
            }
        }
        dependencies.putIfAbsent(
                highest.path, new Dependency(highest, reads.get(highest.path).version(), null, false));
    }

    /** Reads the node at {@code at} within this transaction (recording a read dependency), returning empty when absent. */
    public <T> Optional<T> find(At<T> at) {
        mayRead();
        Address<T> a = db.resolve(at);
        points(List.of(a));
        Read r = read(a);
        depend(a);
        @SuppressWarnings("unchecked")
        T entity = (T) r.entity();
        return Optional.ofNullable(entity);
    }

    /** With a field named, the node and everything under it are depended on. */
    @SafeVarargs
    public final <T> T get(At<T> at, Field<T, ?>... fetch) {
        mayRead();
        Address<T> a = db.resolve(at);
        if (fetch.length == 0) {
            return find(a).orElseThrow(() -> db.missing(a, null));
        }
        JsonNode node;
        try {
            node = db.link.node(a.path, Map.of("fetch", db.fetchOf(a.info, fetch)));
        } catch (OliviaDbException.NotFoundException e) {
            // The absence is a read of the work: it is established with a version, and depended on.
            find(a);
            throw db.missing(a, e);
        }
        String version = node.path("version").asText();
        @SuppressWarnings("unchecked")
        T entity = (T) db.build(a.info, a, node, version, this);
        Dependency had = dependencies.get(a.path);
        dependencies.put(a.path, new Dependency(a, had == null ? version : had.since(), node, true));
        reads.putIfAbsent(a.path, new Read(entity, node, version));
        guard(entity);
        return entity;
    }

    private void guard(Object entity) {
        State s = db.state(entity);
        s.guarded = true;
        Info info = s.address.info.disc == null ? s.address.info : db.info(entity.getClass());
        for (Info.Collection c : info.children.values()) {
            Object held = Reflect.get(c.field(), entity);
            if (held instanceof Children<?> children && children.loaded()) {
                children.first().forEach(this::guard);
            }
        }
    }

    /** Batch-reads all addresses in {@code at} in order, recording read dependencies; throws on 404 if any node is absent. */
    public <T> List<T> getAll(List<? extends At<T>> at) {
        mayRead();
        List<Address<?>> addresses = new ArrayList<>(at.size());
        at.forEach(x -> addresses.add(db.resolve(x)));
        points(addresses);
        List<T> out = new ArrayList<>(addresses.size());
        for (Address<?> a : addresses) {
            Read r = read(a);
            depend(a);
            if (r.node() == null) {
                throw db.missing(a, null);
            }
            @SuppressWarnings("unchecked")
            T entity = (T) r.entity();
            out.add(entity);
        }
        return out;
    }

    /** Reads at once and depends on nothing: what is saved of it is guarded then. */
    public <T> T peek(At<T> at) {
        mayRead();
        Address<T> a = db.resolve(at);
        points(List.of(a));
        Read r = read(a);
        if (r.node() == null) {
            throw db.missing(a, null);
        }
        @SuppressWarnings("unchecked")
        T entity = (T) r.entity();
        return entity;
    }

    /** The nodes of an index listing of a child type: read, not depended on. */
    List<Object> unguarded(List<Address<?>> addresses) {
        points(addresses);
        return addresses.stream()
                .map(a -> read(a).entity())
                .filter(e -> e != null)
                .toList();
    }

    /** The children of a parent; the commit depends on the whole parent. */
    public <T> Listing<T> list(Class<T> type, Object parent) {
        mayRead();
        Info info = db.info(type);
        Address<?> p = Repository.listed(db, info, parent);
        if (p == null) {
            throw new IllegalArgumentException("a transaction cannot depend on a list of roots: listUnguarded");
        }
        Listing<T> l = new Listing<>(db, info, p, null, this);
        return l.guarded(version -> {
            Dependency had = dependencies.get(p.path);
            if (had == null || !had.subtree()) {
                dependencies.put(p.path, new Dependency(p, had == null ? version : had.since(), null, true));
            }
        });
    }

    /** Lists root nodes of {@code type} without adding a commit-time dependency guard. */
    public <T> Listing<T> listUnguarded(Class<T> type) {
        mayRead();
        Info info = db.info(type);
        if (info.parent != null) {
            throw new IllegalArgumentException(type.getSimpleName() + " is a child: list(type, parent)");
        }
        return new Listing<>(db, info, null, null, this);
    }

    /** Looks up one node by a single-field unique index without adding a commit-time dependency guard. */
    public <T, V> Optional<T> findByUnguarded(Class<T> type, Field<T, V> field, V value) {
        return findByUnguarded(type, List.of(field), List.of(value));
    }

    /** Looks up one node by a composite unique index without adding a commit-time dependency guard. */
    public <T> Optional<T> findByUnguarded(Class<T> type, List<Field<T, ?>> fields, List<?> values) {
        mayRead();
        @SuppressWarnings("unchecked")
        Optional<T> found = (Optional<T>) Lookup.find(db, db.info(type), fields, values, this);
        return found;
    }

    /** Lists nodes through an index on {@code field} without adding a commit-time dependency guard. */
    public <T, V> Listing<T> listByUnguarded(Class<T> type, Field<T, V> field) {
        return listByUnguarded(type, List.of(field), List.of());
    }

    /** Lists nodes through an index matching {@code field = value} without adding a commit-time dependency guard. */
    public <T, V> Listing<T> listByUnguarded(Class<T> type, Field<T, V> field, V value) {
        return listByUnguarded(type, List.of(field), List.of(value));
    }

    /** Lists nodes through an index matching {@code fields} against {@code values} without adding a commit-time dependency guard. */
    public <T> Listing<T> listByUnguarded(Class<T> type, List<Field<T, ?>> fields, List<?> values) {
        mayRead();
        Info info = db.info(type);
        return new Listing<>(db, info, null, Lookup.index(info, fields, values), this);
    }

    // ---- writes ----

    @SuppressWarnings("unchecked")
    private <T> Receipt<T> queue(Op o) {
        queued = true;
        writes.add(o);
        return (Receipt<T>) o.receipt;
    }

    /** Queues an insert of root {@code entity} in this transaction. */
    public <T> Receipt<T> insert(T entity) {
        open();
        return queue(db.insert(null, entity));
    }

    /** Queues an insert of child {@code entity} under {@code parent} in this transaction. */
    public <T> Receipt<T> insertUnder(Object parent, T entity) {
        open();
        return queue(db.insert(db.target(parent), entity));
    }

    private State mine(Object entity) {
        State s = db.loaded(entity);
        if (s.txn != this) {
            throw new StaleEntityException(s.address + ": save and delete take objects this run read");
        }
        return s;
    }

    private void ifVersion(Address<?> a, Version version) {
        if (version != null) {
            given.add(db.since(a, version));
        }
    }

    private <T> Receipt<T> changed(T before, T after, boolean update, boolean byField, Version ifVersion) {
        open();
        State s = mine(before);
        EntityDb.Change c = db.change(before, after, update);
        if (!saved.add(s.address.path)) {
            throw new DuplicateWriteException(s.address + ": saved twice in one run");
        }
        queued = true;
        ifVersion(s.address, ifVersion);
        if (c.fields().isEmpty()) {
            Receipt<T> r = new Receipt<>(s.address);
            quiet.add(() -> EntityDb.unchanged(r, s));
            return r;
        }
        if (byField) {
            // The check of the loaded values is what guards it, in the order of the calls.
            queueCheck(c.check());
        } else if (!s.guarded) {
            dependencies.putIfAbsent(s.address.path, new Dependency(s.address, s.version.toString(), null, false));
        }
        return queue(c.write());
    }

    private void queueCheck(Op check) {
        writes.add(check);
    }

    /** Queues an update for fields modified on {@code entity} (loaded in this run), guarded by its loaded version. */
    public <T> Receipt<T> save(T entity) {
        return changed(entity, entity, false, false, null);
    }

    /**
     * As {@link #save(Object)}, with the {@code ifVersion} of {@link EntityDb#save(Object, Version)}; a run it refuses
     * is not repeated.
     */
    public <T> Receipt<T> save(T entity, Version ifVersion) {
        return changed(entity, entity, false, false, ifVersion);
    }

    /** As {@link #update(Object, Object)}, with the {@code ifVersion} of {@link #save(Object, Version)}. */
    public <T> Receipt<T> update(T before, T after, Version ifVersion) {
        return changed(before, after, true, false, ifVersion);
    }

    /** Queues an update for differences between {@code before} and {@code after}, guarded by {@code before}'s loaded version. */
    public <T> Receipt<T> update(T before, T after) {
        return changed(before, after, true, false, null);
    }

    /** As {@link EntityDb#changeCase}, queued into this transaction. */
    public <T> Receipt<T> changeCase(Object loaded, T next) {
        open();
        State s = mine(loaded);
        Op write = db.caseChange(loaded, next);
        if (!saved.add(s.address.path)) {
            throw new DuplicateWriteException(s.address + ": saved twice in one run");
        }
        if (!s.guarded) {
            dependencies.putIfAbsent(s.address.path, new Dependency(s.address, s.version.toString(), null, false));
        }
        return queue(write);
    }

    /** Queues an update for fields modified on {@code entity} guarded per changed field rather than whole-node version. */
    public <T> Receipt<T> saveByField(T entity) {
        return changed(entity, entity, false, true, null);
    }

    /** Queues an update for differences between {@code before} and {@code after} guarded per changed field. */
    public <T> Receipt<T> updateByField(T before, T after) {
        return changed(before, after, true, true, null);
    }

    /** Queues an unconditional delete of the node at {@code address}. */
    public <T> Receipt<T> delete(Address<T> address) {
        open();
        return queue(db.deletion(db.resolve(address), null));
    }

    /** As {@link #delete(Address)}, only if the node was not written since {@code ifVersion}. */
    public <T> Receipt<T> delete(Address<T> address, Version ifVersion) {
        open();
        ifVersion(db.resolve(address), ifVersion);
        return delete(address);
    }

    /** As {@link #delete(Object)}, and only if the node was not written since {@code ifVersion} either. */
    public <T> Receipt<T> delete(T entity, Version ifVersion) {
        open();
        ifVersion(mine(entity).address, ifVersion);
        return delete(entity);
    }

    /** Queues a delete of {@code entity} (loaded in this run), guarded by its loaded version. */
    public <T> Receipt<T> delete(T entity) {
        open();
        State s = mine(entity);
        if (!s.guarded) {
            dependencies.putIfAbsent(s.address.path, new Dependency(s.address, s.version.toString(), null, false));
        }
        return queue(db.deletion(s.address, entity));
    }

    /** Queues an atomic server-side increment of numeric {@code field} by {@code amount} at {@code target}. */
    public <T, V> Receipt<T> increment(Address<T> target, NumericField<T, V> field, V amount) {
        open();
        return queue(db.one(target, field, amount, true));
    }

    /** Queues an atomic server-side increment of numeric {@code field} by {@code amount} on {@code target}. */
    public <T, V> Receipt<T> increment(T target, NumericField<T, V> field, V amount) {
        open();
        return queue(db.one(target, field, amount, true));
    }

    /** Queues a single-field update setting {@code field} to {@code value} at {@code target}. */
    public <T, V> Receipt<T> set(Address<T> target, Field<T, V> field, V value) {
        open();
        return queue(db.one(target, field, value, false));
    }

    /** Queues a single-field update setting {@code field} to {@code value} on {@code target}. */
    public <T, V> Receipt<T> set(T target, Field<T, V> field, V value) {
        open();
        return queue(db.one(target, field, value, false));
    }

    /** Queues a precondition check that {@code condition} holds on {@code target} at commit time (412 otherwise). */
    public <T> void check(Address<T> target, Condition<T> condition) {
        open();
        queue(db.check(target, condition, null));
    }

    /** Queues a precondition check that {@code condition} holds on {@code target} at commit time (412 otherwise). */
    public <T> void check(T target, Condition<T> condition) {
        open();
        queue(db.check(target, condition, null));
    }

    /** Queues a precondition check on {@code target}, mapping a 412 refusal to an instance of {@code raises}. */
    public <T> void check(Address<T> target, Condition<T> condition, Class<? extends RuntimeException> raises) {
        open();
        queue(db.check(target, condition, raises));
    }

    /** Queues a precondition check on {@code target}, mapping a 412 refusal to an instance of {@code raises}. */
    public <T> void check(T target, Condition<T> condition, Class<? extends RuntimeException> raises) {
        open();
        queue(db.check(target, condition, raises));
    }

    /** Queues a declared schema condition check on {@code target} (failing with 412 or the condition's mapped exception). */
    public <T> void require(Address<T> target, Condition<T> condition) {
        open();
        queue(db.require(target, condition));
    }

    /** Queues a declared schema condition check on {@code target} (failing with 412 or the condition's mapped exception). */
    public <T> void require(T target, Condition<T> condition) {
        open();
        queue(db.require(target, condition));
    }

    // ---- the end ----

    private void holders() {
        if (!held) {
            throw new IllegalStateException("runTxn ends its transaction itself: return from the work, or throw");
        }
    }

    /** Commits a transaction of {@link EntityDb#begin}; it has ended afterwards, whatever the outcome. */
    public void commit() {
        holders();
        boolean committed = false;
        try {
            commit((String) null);
            committed = true;
        } finally {
            end(committed);
        }
    }

    /** Ends a transaction of {@link EntityDb#begin} without sending anything; its objects are stale. */
    public void rollback() {
        holders();
        open();
        end(false);
    }

    void commit(String key) {
        open();
        done = true;
        List<Op> checks = new ArrayList<>();
        for (Dependency d : dependencies.values()) {
            var json = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                    .objectNode()
                    .put("op", "unchanged")
                    .put("path", d.address().path)
                    .put("since", d.since());
            if (d.subtree()) {
                json.put("scope", "aggregate");
            }
            checks.add(new Op(Op.Kind.CHECK, json, d.address().info, d.address()));
        }
        checks.addAll(given);
        if (writes.isEmpty()) {
            if (!checks.isEmpty()) {
                if (given.isEmpty()
                        && checks.size() <= BATCH
                        && dependencies.values().stream().noneMatch(Dependency::subtree)) {
                    confirm();
                } else {
                    db.commit(checks, List.of(), key);
                }
            }
        } else {
            db.commit(checks, writes, key);
        }
        quiet.forEach(Runnable::run);
    }

    /** One batchGet of the depended nodes: each the same layout and fields, and each absent one still absent. */
    private void confirm() {
        List<Dependency> all = List.copyOf(dependencies.values());
        List<JsonNode> results =
                db.batch(all.stream().map(d -> d.address().path).toList(), new String[1]);
        for (int i = 0; i < all.size(); i++) {
            JsonNode was = all.get(i).node();
            JsonNode now = results.get(i).path("status").asInt() == 404
                    ? null
                    : results.get(i).path("node");
            boolean same = was == null || now == null
                    ? was == now
                    : was.path("layout").equals(now.path("layout"))
                            && was.path("fields").equals(now.path("fields"));
            if (!same) {
                var problem = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                        .objectNode()
                        .put("type", "https://olivia-db.com/problems/precondition-failed")
                        .put("reason", "changed")
                        .put("path", all.get(i).address().path)
                        .put("detail", all.get(i).address().path + ": changed while the transaction read it")
                        .put("retryable", false);
                throw new ConcurrentUpdateException(412, problem, true);
            }
        }
    }

    /** After the commit its objects are free; of a refused or abandoned run they are stale. */
    void end(boolean committed) {
        done = true;
        for (Object o : objects) {
            State s = db.state(o);
            if (s != null && s.txn == this) {
                s.txn = null;
                if (!committed) {
                    s.stale = true;
                }
            }
        }
    }
}
