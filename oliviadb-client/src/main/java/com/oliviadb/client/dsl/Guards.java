// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The conditions a write states in the same transaction, with no read before it (spec {@code
 * native-protocol.md} 4.11): {@code where} (the node as it is), {@code after} (as the update leaves
 * it), {@code if_version} (it has not changed since; {@link #aggregate} also nothing below it) and
 * {@code returning} (the node's values after the update, in {@link Written.Result#json}). A refusal
 * is a {@code ConditionFailedException} or a {@code StaleRecordException}.
 *
 * <p>OliviaDB/oliviadb#561, #321.
 */
public final class Guards {
    private final ArrayNode where = Conn.object().putArray("w");
    private final ArrayNode after = Conn.object().putArray("a");
    private final java.util.List<com.oliviadb.client.DeclaredCondition> require = new java.util.ArrayList<>();
    private Long ifVersion;
    private boolean aggregate;
    private boolean returningAll;
    private final java.util.List<String> returning = new java.util.ArrayList<>();

    private Guards() {}

    /** No conditions yet. */
    public static Guards none() {
        return new Guards();
    }

    /** The node must be as {@code w} says (the generated conditions, as for {@code Txn.check}). */
    public <W extends Where> Guards where(W w) {
        where.addObject().set("cond", w.body());
        check(where, "where");
        return this;
    }

    /** As {@link #where(Where)}, named: a refusal names the condition ({@code condition_name}). */
    public <W extends Where> Guards where(String name, W w) {
        where.addObject().put("name", name).set("cond", w.body());
        check(where, "where");
        return this;
    }

    /** The node must be as {@code w} says after the update. */
    public <W extends Where> Guards after(W w) {
        after.addObject().set("cond", w.body());
        check(after, "after");
        return this;
    }

    /** As {@link #after(Where)}, named. */
    public <W extends Where> Guards after(String name, W w) {
        after.addObject().put("name", name).set("cond", w.body());
        check(after, "after");
        return this;
    }

    /**
     * Conditions the schema declares on the node's type must hold (spec {@code native-protocol.md} 4.11,
     * capability {@code txn.require}); one of another type is refused before anything is sent.
     *
     * @param conditions generated constants ({@code Account.Condition.OPEN})
     * @return this
     */
    public Guards require(com.oliviadb.client.DeclaredCondition... conditions) {
        require.addAll(java.util.List.of(conditions));
        return this;
    }

    /** The node has not changed since version {@code v} (a 412 otherwise). */
    public Guards ifVersion(long v) {
        if (v < 0) {
            throw new IllegalArgumentException("a version is not negative: " + v);
        }
        this.ifVersion = v;
        return this;
    }

    /** With {@link #ifVersion}: nothing below the node has changed either. */
    public Guards aggregate() {
        this.aggregate = true;
        return this;
    }

    /** Answer the node's values after the update. */
    public Guards returning() {
        this.returningAll = true;
        return this;
    }

    /** Answer these fields' values after the update (wire field names). */
    public Guards returning(String... fields) {
        if (fields.length == 0) {
            throw new IllegalArgumentException("returning: name at least one field, or use returning()");
        }
        returning.addAll(java.util.List.of(fields));
        return this;
    }

    private static void check(ArrayNode list, String what) {
        if (list.size() > 16) {
            throw new IllegalArgumentException(what + ": at most 16 conditions");
        }
    }

    /** Puts the members into the operation {@code o}; {@code update}: also {@code after} and {@code returning}. */
    void into(ObjectNode o, boolean update) {
        if (!require.isEmpty()) {
            String[] levels = o.path("path").asText().split("/");
            StringBuilder node = new StringBuilder(levels[0]);
            for (int i = 2; i < levels.length; i += 2) {
                node.append('/').append(levels[i]);
            }
            ArrayNode names = o.putArray("require");
            for (com.oliviadb.client.DeclaredCondition c : require) {
                if (!c.nodeType().contentEquals(node)) {
                    throw new IllegalArgumentException("require: " + c.conditionName() + " is a condition of "
                            + c.nodeType() + ", not of " + node);
                }
                names.add(c.conditionName());
            }
        }
        if (!where.isEmpty()) {
            o.set("where", where);
        }
        if (ifVersion != null) {
            o.put("if_version", Long.toUnsignedString(ifVersion));
            if (aggregate) {
                o.put("scope", "aggregate");
            }
        } else if (aggregate) {
            throw new IllegalStateException("aggregate(): give ifVersion too");
        }
        if (!update) {
            if (!after.isEmpty() || returningAll || !returning.isEmpty()) {
                throw new IllegalStateException("a delete has no after or returning");
            }
            return;
        }
        if (!after.isEmpty()) {
            o.set("after", after);
        }
        if (returningAll) {
            o.put("returning", true);
        } else if (!returning.isEmpty()) {
            ArrayNode r = o.putArray("returning");
            returning.forEach(r::add);
        }
    }
}
