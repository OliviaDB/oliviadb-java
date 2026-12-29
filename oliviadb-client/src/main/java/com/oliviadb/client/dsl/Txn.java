// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * The operations of one transaction, collected by {@link Db#txn}'s function on the calling thread
 * and sent as one request when the function returns. Not thread-safe and not to be kept: use it
 * only inside that function.
 */
public final class Txn {
    private final Db db;
    final List<ObjectNode> ops = new ArrayList<>() {
        @Override
        public boolean add(ObjectNode op) {
            if (sent) {
                throw new IllegalStateException(
                        "the transaction was already sent: an operation added now would never reach the server");
            }
            return super.add(op);
        }
    };
    private boolean sent;
    /** The path and version of the nodes this run read itself: only such a version makes a run repeatable. */
    private final Set<String> seen = new HashSet<>();

    private final int attempt;
    final List<Bound<?>> bindings = new ArrayList<>();

    /** Seal the transaction as it is sent; a second send of it is an error too. */
    void seal() {
        if (sent) {
            throw new IllegalStateException("the transaction was already sent");
        }
        sent = true;
    }

    Txn(Db db) {
        this(db, 1);
    }

    Txn(Db db, int attempt) {
        this.db = db;
        this.attempt = attempt;
    }

    /**
     * The number of the run of the function in {@link Db#txnValue} (1, then 2, ... after each
     * unchanged-precondition retry): a function that is run again sees it, and must not repeat
     * side effects.
     *
     * @return the run's number, from 1
     */
    public int attempt() {
        return attempt;
    }

    /**
     * Read a node now; its version is what {@link #unchangedSince} takes. The read is <b>not part
     * of the transaction</b>: it is the newest version at this moment, and the commit does not
     * depend on it unless the function gives the version to {@link #unchangedSince} (or uses
     * {@link #updateChecked}, which does).
     */
    public <M, P extends CanGet & NodePath<M>> Versioned<M> get(P p) {
        Versioned<M> found = db.readOne(p, Map.of());
        saw(p.path().text(), found.version());
        return found;
    }

    private void saw(String path, long version) {
        seen.add(path + "\n" + Long.toUnsignedString(version));
    }

    /**
     * Whether another run can succeed where this one was refused: the version the refused operation
     * states was read by this run, so the next run reads a newer one. A version the caller gave is
     * the same in every run (OliviaDB/oliviadb#351).
     */
    boolean mayRunAgain(OliviaDbException refusal) {
        List<String> guards = new ArrayList<>(ops.size());
        for (ObjectNode op : ops) {
            com.fasterxml.jackson.databind.JsonNode v = op.has("since") ? op.get("since") : op.get("if_version");
            guards.add(v == null ? null : op.path("path").asText() + "\n" + v.asText());
        }
        java.util.OptionalInt i = refusal.opIndex();
        if (i.isPresent() && i.getAsInt() < guards.size()) {
            String guard = guards.get(i.getAsInt());
            return guard != null && seen.contains(guard);
        }
        guards.removeIf(java.util.Objects::isNull);
        return !guards.isEmpty() && seen.containsAll(guards);
    }

    /**
     * {@link #get} whose node is part of the transaction: the commit fails with a 412 when the node
     * changed after this read ({@link #unchangedSince} the version returned, spec {@code sdk-dsl.md} 3),
     * and {@link Db#txn} then runs the function again. What is under the node is not covered:
     * {@link #unchangedSinceAggregate} covers it.
     *
     * @param p the node
     * @return the node and the version it was read at
     */
    public <M, P extends CanGet & NodePath<M>> Versioned<M> read(P p) {
        Versioned<M> found = get(p);
        unchangedSince(p, found.version());
        return found;
    }

    /** Queues an insert of {@code n} into collection {@code c} in this transaction. */
    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n) {
        insert(c, n, null);
    }

    /** Queues an insert of {@code n} into collection {@code c} at {@code position} in this transaction. */
    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n, Position position) {
        Db.InsertOp op = Db.insertOp(c, n, position);
        ObjectNode o = Conn.object().put("op", "insert").put("path", op.path().text());
        o.setAll(op.body());
        ops.add(o);
    }

    /**
     * Insert the node if absent or set its fields if present (an optional field that is null is cleared). The path and insert model must
     * identify the same node. The server checks the insert or update grant as applicable;
     * existing children are not replaced.
     */
    public <M, N, P extends NodePath<M>, C extends CanPut & CollPath<M, N>> void put(P path, C collection, N node) {
        // A put writes the whole node: an optional field that is null is sent as null (it clears the
        // field of a node that exists) rather than left out, which would keep the old value.
        Db.InsertOp op = Db.insertOp(collection, node, null, true);
        if (!path.path().text().equals(op.path().text())) {
            throw new IllegalArgumentException("put: the key of the insert model does not match the node path");
        }
        ops.add(Conn.object().put("op", "put").put("path", op.path().text()).setAll(op.body()));
    }

    /** Insert using a key bound by an earlier add in this transaction. */
    public <M, K extends Number, V, C extends CollPath<M, ?> & CanInsertBound<K, V>> void insert(
            C collection, Bound<K> key, V fields) {
        Path path = collection.path().level(key.key(this));
        ObjectNode o = Conn.object().put("op", "insert").put("path", path.text());
        o.set(
                "fields",
                ModelType.encode(collection.type().decl(), Db.newFields(collection.type(), fields), Conn.object()));
        ops.add(o);
    }

    /** Require the generated comparisons to hold when this operation runs. */
    public <M, W extends Where, P extends CanCheck<W> & NodePath<M>> void check(P path, UnaryOperator<W> f) {
        ObjectNode body = f.apply(path.where()).body();
        ops.add(Conn.object().put("op", "check").put("path", path.path().text()).set("where", body));
    }

    /** Bind the new value of a field that the patch adds to. */
    public <M, X extends Patch, T extends Number, P extends CanUpdate<X> & NodePath<M>> Bound<T> updateAs(
            P path, UnaryOperator<X> f, AddedField<M, T> field) {
        ObjectNode body = f.apply(path.patch()).body(path.type());
        if (!body.path("add").has(field.name())) {
            throw new IllegalArgumentException("cannot bind " + field.name() + ": the patch does not add to it");
        }
        int index = ops.size();
        String name = "b" + index;
        ObjectNode o = Conn.object()
                .put("op", "update")
                .put("path", Db.stable(path).text())
                .setAll(body);
        o.putObject("as").put(name, field.name());
        Bound<T> bound = new Bound<>(this, name, index, field);
        ops.add(o);
        bindings.add(bound);
        return bound;
    }

    /** Queues an update of node {@code p} using pre-built {@code patch} in this transaction. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void updateWith(P p, X patch) {
        ObjectNode o =
                Conn.object().put("op", "update").put("path", Db.stable(p).text());
        o.setAll(patch.body(p.type()));
        ops.add(o);
    }

    /** {@code t.update(path, a -> a.addBalance(..))}: the patch from an empty one. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void update(P p, UnaryOperator<X> f) {
        updateWith(p, f.apply(p.patch()));
    }

    /**
     * An update with conditions and {@code returning} ({@link Guards}); the answer is in {@link Written#results()},
     * and the handle's {@link Returning#in} reads the node as the generated model after the commit.
     */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> Returning<M> update(
            P p, UnaryOperator<X> f, Guards g) {
        String path = Db.stable(p).text();
        ObjectNode o = Conn.object().put("op", "update").put("path", path);
        o.setAll(f.apply(p.patch()).body(p.type()));
        g.into(o, true);
        ops.add(o);
        return new Returning<>(ops.size() - 1, p.type(), path);
    }

    /** A delete with {@code where} and {@code ifVersion} ({@link Guards}). */
    public <M, P extends CanDelete & NodePath<M>> void delete(P p, Guards g) {
        ObjectNode o =
                Conn.object().put("op", "delete").put("path", Db.stable(p).text());
        g.into(o, false);
        ops.add(o);
    }

    private String idempotencyKey;

    /**
     * Send the transaction under this idempotency key (1 to 255 characters; the profile must say
     * {@code idempotency keep <duration>}): a repeat within that time answers the stored result
     * ({@link Written#replayed()}) and writes nothing; the same key with another request is a
     * conflict (OliviaDB/oliviadb#322). Part of the function, so a run again after a retry keeps it.
     */
    public void idempotencyKey(String key) {
        checkKey(key);
        this.idempotencyKey = key;
    }

    static void checkKey(String key) {
        int n = key == null ? 0 : key.codePointCount(0, key.length());
        if (n < 1 || n > 255) {
            throw new IllegalArgumentException("idempotency key: 1 to 255 characters");
        }
    }

    private String txnId;

    /**
     * Send the transaction under this transaction handle ({@code TxnId.create(..)}, stored by the caller),
     * so that {@link Db#outcome} can be asked about it. One handle is one request: the function is not run
     * again after a refusal.
     */
    public void txnId(String id) {
        this.txnId = java.util.Objects.requireNonNull(id);
    }

    String txnId() {
        return txnId;
    }

    String idempotencyKey() {
        return idempotencyKey;
    }

    /** Queues a delete of node {@code p} in this transaction (fails with 404 if absent). */
    public <M, P extends CanDelete & NodePath<M>> void delete(P p) {
        ops.add(Conn.object().put("op", "delete").put("path", Db.stable(p).text()));
    }

    /** Queues a delete of node {@code p} in this transaction if it exists (no-op if absent). */
    public <M, P extends CanDelete & NodePath<M>> void deleteIfExists(P p) {
        ops.add(Conn.object()
                .put("op", "delete")
                .put("path", Db.stable(p).text())
                .put("if_exists", true));
    }

    /** The transaction applies only if the node is as it was at version {@code v} (412 otherwise). */
    public void unchangedSince(NodePath<?> p, long v) {
        ops.add(Conn.object()
                .put("op", "unchanged")
                .put("path", p.path().text())
                .set("since", Values.toJson(new java.math.BigInteger(Long.toUnsignedString(v)))));
    }

    /**
     * The transaction applies only if the node <b>and everything below it</b> is as it was at
     * version {@code v}: a child changed, added or removed since is a change (412
     * {@code precondition-failed} with {@code scope: "aggregate"}; a version older than the
     * history kept is 410). The check reads the subtree (at most 100 000 nodes), and a profile
     * with {@code rows} rules on the aggregate cannot use it (docs/write-conditions.md of the
     * server).
     */
    public void unchangedSinceAggregate(NodePath<?> p, long v) {
        ops.add(Conn.object()
                .put("op", "unchanged")
                .put("path", p.path().text())
                .put("scope", "aggregate")
                .set("since", Values.toJson(new java.math.BigInteger(Long.toUnsignedString(v)))));
    }

    /**
     * Read the node, give its model to {@code f} for a changed copy, and write back the fields that
     * changed, on the condition that the node is unchanged since the read (a 412 runs the
     * transaction again).
     *
     * <p>An optional field that {@code f} sets to {@code null} is cleared; a required one set to
     * {@code null}, and a change to a key, a path, a child listing or a field the profile does not
     * write, throw {@link IllegalArgumentException} instead of being dropped.
     */
    public <M, X extends Patch, P extends CanGet & CanUpdate<X> & NodePath<M>> void updateChecked(
            P p, UnaryOperator<M> f) {
        Db.stable(p);
        Versioned<M> before = db.readOne(p, Map.of());
        saw(p.path().text(), before.version());
        M after = f.apply(before.model());
        p.type().refuseUnwritableChange(before.model(), after);
        ObjectNode was = p.type().writableFieldsClearing(before.model());
        ObjectNode now = p.type().writableFieldsClearing(after);
        ObjectNode changed = Conn.object();
        for (Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> it = now.fields(); it.hasNext(); ) {
            Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> e = it.next();
            if (!e.getValue().equals(was.get(e.getKey()))) {
                changed.set(e.getKey(), e.getValue());
            }
        }
        unchangedSince(p, before.version());
        if (!changed.isEmpty()) {
            ops.add((ObjectNode) Conn.object()
                    .put("op", "update")
                    .put("path", p.path().text())
                    .set("fields", changed));
        }
    }
}
