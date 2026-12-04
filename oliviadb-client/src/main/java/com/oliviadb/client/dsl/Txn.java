// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The operations of one transaction, collected by {@link Db#txn}'s function on the calling thread
 * and sent as one request when the function returns. Not thread-safe and not to be kept: use it
 * only inside that function.
 */
public final class Txn {
    private final Db db;
    final List<ObjectNode> ops = new ArrayList<>();

    Txn(Db db) {
        this.db = db;
    }

    /** Read a node now; its version is what {@link #unchangedSince} takes. */
    public <M, P extends CanGet & NodePath<M>> Versioned<M> get(P p) {
        return db.readOne(p, Map.of());
    }

    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n) {
        insert(c, n, null);
    }

    public <M, N, C extends CanInsert & CollPath<M, N>> void insert(C c, N n, Position position) {
        Db.InsertOp op = Db.insertOp(c, n, position);
        ObjectNode o = Conn.object().put("op", "insert").put("path", op.path().text());
        o.setAll(op.body());
        ops.add(o);
    }

    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void updateWith(P p, X patch) {
        ObjectNode o = Conn.object().put("op", "update").put("path", p.path().text());
        o.setAll(patch.body(p.type()));
        ops.add(o);
    }

    /** {@code t.update(path, a -> a.addBalance(..))}: the patch from an empty one. */
    public <M, X extends Patch, P extends CanUpdate<X> & NodePath<M>> void update(P p, UnaryOperator<X> f) {
        updateWith(p, f.apply(p.patch()));
    }

    public <M, P extends CanDelete & NodePath<M>> void delete(P p) {
        ops.add(Conn.object().put("op", "delete").put("path", p.path().text()));
    }

    public <M, P extends CanDelete & NodePath<M>> void deleteIfExists(P p) {
        ops.add(Conn.object().put("op", "delete").put("path", p.path().text()).put("if_exists", true));
    }

    /** The transaction applies only if the node is as it was at version {@code v} (412 otherwise). */
    public void unchangedSince(NodePath<?> p, long v) {
        ops.add(Conn.object()
                .put("op", "unchanged")
                .put("path", p.path().text())
                .set("since", Values.toJson(new java.math.BigInteger(Long.toUnsignedString(v)))));
    }

    /**
     * Read the node, give its model to {@code f} for a changed copy, and write back the fields that
     * changed, on the condition that the node is unchanged since the read (a 412 runs the
     * transaction again).
     */
    public <M, X extends Patch, P extends CanGet & CanUpdate<X> & NodePath<M>> void updateChecked(
            P p, UnaryOperator<M> f) {
        Versioned<M> before = db.readOne(p, Map.of());
        ObjectNode was = p.type().writableFields(before.model());
        ObjectNode now = p.type().writableFields(f.apply(before.model()));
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
