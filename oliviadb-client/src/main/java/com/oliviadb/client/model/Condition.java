// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Objects;

/**
 * A condition on the values of a node of type {@code T}: a comparison of a {@link Field} ({@code
 * Customer_.BALANCE.ge(total)}), a joining of conditions, or a condition the schema declares ({@code Customer_.FUNDS}),
 * which {@code require} takes.
 *
 * @param <T> the node's class
 */
public final class Condition<T> {
    private final Class<T> owner;
    private final ObjectNode wire;
    private final String declared;

    private Condition(Class<T> owner, ObjectNode wire, String declared) {
        this.owner = owner;
        this.wire = wire;
        this.declared = declared;
    }

    /** A declared condition, for the generated metamodel. */
    public static <T> Condition<T> declared(Class<T> owner, String name) {
        return new Condition<>(owner, null, Objects.requireNonNull(name));
    }

    static <T> Condition<T> compare(Field<T, ?> field, String op, Object value) {
        ObjectNode o = JsonNodeFactory.instance.objectNode();
        o.putObject(field.name()).set(op, Codecs.wire(value));
        return new Condition<>(field.owner(), o, null);
    }

    private Condition<T> join(String word, Condition<T> other) {
        ObjectNode o = JsonNodeFactory.instance.objectNode();
        ArrayNode a = o.putArray(word);
        a.add(wire());
        a.add(other.wire());
        return new Condition<>(owner, o, null);
    }

    /** Combines this condition with {@code other} using logical AND. */
    public Condition<T> and(Condition<T> other) {
        return join("and", other);
    }

    /** Combines this condition with {@code other} using logical OR. */
    public Condition<T> or(Condition<T> other) {
        return join("or", other);
    }

    /** Negates this condition using logical NOT. */
    public Condition<T> not() {
        ObjectNode o = JsonNodeFactory.instance.objectNode();
        o.set("not", wire());
        return new Condition<>(owner, o, null);
    }

    Class<T> owner() {
        return owner;
    }

    /** The declared condition's name, or null. */
    String declaredName() {
        return declared;
    }

    ObjectNode wire() {
        if (wire == null) {
            throw new IllegalArgumentException(
                    declared + " is a condition the schema declares: name it in require, not in check or where");
        }
        return wire;
    }

    @Override
    public String toString() {
        return declared != null ? declared : wire.toString();
    }
}
