// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

/**
 * The conditions a write states in the same transaction (spec native-protocol.md 4.11): {@code where}, {@code
 * after}, {@code if_version} ({@link #aggregate} also nothing below) and {@code returning}.
 */
public final class Guards {
    private final List<Condition> where = new ArrayList<>();
    private final List<Condition> after = new ArrayList<>();
    private Version ifVersion;
    private boolean aggregate;
    private boolean returning;
    private List<String> returningFields = List.of();
    private boolean ifExists;
    private final List<com.oliviadb.client.DeclaredCondition> require = new ArrayList<>();

    private Guards() {}

    /**
     * No conditions yet.
     *
     * @return an empty set
     */
    public static Guards none() {
        return new Guards();
    }

    /**
     * The node must be as the condition says.
     *
     * @param c the condition
     * @return this
     */
    public Guards where(Condition c) {
        where.add(c);
        return this;
    }

    /**
     * The node must be as the condition says after the update.
     *
     * @param c the condition
     * @return this
     */
    public Guards after(Condition c) {
        after.add(c);
        return this;
    }

    /**
     * The node has not changed since this version.
     *
     * @param v the version
     * @return this
     */
    public Guards ifVersion(Version v) {
        this.ifVersion = v;
        return this;
    }

    /**
     * With {@link #ifVersion}: nothing below the node has changed either.
     *
     * @return this
     */
    public Guards aggregate() {
        this.aggregate = true;
        return this;
    }

    /**
     * Answer the node's values after the update (see {@code V2Db.update} with a read function).
     *
     * @return this
     */
    public Guards returning() {
        this.returning = true;
        return this;
    }

    /**
     * Answer these fields only.
     *
     * @param fields wire field names
     * @return this
     */
    public Guards returning(String... fields) {
        this.returningFields = List.of(fields);
        return this;
    }

    /**
     * A delete of a node that is missing deletes nothing.
     *
     * @return this
     */
    public Guards ifExists() {
        this.ifExists = true;
        return this;
    }

    /**
     * Conditions the schema declares on the node's type must hold (spec native-protocol.md 4.11, capability
     * {@code txn.require}); one of another type is refused before anything is sent.
     *
     * @param conditions generated constants
     * @return this
     */
    public Guards require(com.oliviadb.client.DeclaredCondition... conditions) {
        require.addAll(List.of(conditions));
        return this;
    }

    boolean returnsValues() {
        return returning || !returningFields.isEmpty();
    }

    /** Puts the members into the operation; {@code update}: also {@code after} and {@code returning}. */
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
                    throw new WireException("require: " + c.conditionName() + " is a condition of " + c.nodeType()
                            + ", not of " + node);
                }
                names.add(c.conditionName());
            }
        }
        if (!where.isEmpty()) {
            ArrayNode a = o.putArray("where");
            where.forEach(c -> a.add(c.wire()));
        }
        if (ifVersion != null) {
            o.put("if_version", ifVersion.toString());
            if (aggregate) {
                o.put("scope", "aggregate");
            }
        } else if (aggregate) {
            throw new WireException("aggregate: give ifVersion too");
        }
        if (!update) {
            if (!after.isEmpty() || returnsValues()) {
                throw new WireException("a delete has no after or returning");
            }
            if (ifExists) {
                o.put("if_exists", true);
            }
            return;
        }
        if (!after.isEmpty()) {
            ArrayNode a = o.putArray("after");
            after.forEach(c -> a.add(c.wire()));
        }
        if (!returningFields.isEmpty()) {
            ArrayNode r = JsonNodeFactory.instance.arrayNode();
            returningFields.forEach(r::add);
            o.set("returning", r);
        } else if (returning) {
            o.put("returning", true);
        }
    }
}
