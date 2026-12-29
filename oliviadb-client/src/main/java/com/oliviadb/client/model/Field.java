// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.Objects;

/**
 * A member of an entity class: a field, a key part or a child collection. The annotation processor writes one constant
 * per member into the class's metamodel ({@code Customer_.BALANCE}); no call takes a field name as text.
 *
 * @param <T> the class that declares the member
 * @param <V> the member's type
 */
public class Field<T, V> {
    private final Class<T> owner;
    private final String name;

    Field(Class<T> owner, String name) {
        this.owner = Objects.requireNonNull(owner);
        this.name = Objects.requireNonNull(name);
    }

    /** For the generated metamodel. */
    public static <T, V> Field<T, V> of(Class<T> owner, String name) {
        return new Field<>(owner, name);
    }

    Class<T> owner() {
        return owner;
    }

    String name() {
        return name;
    }

    /** The field equals the value ({@code null}: the field has no value). */
    public Condition<T> eq(V value) {
        return Condition.compare(this, "eq", value);
    }

    /** The field differs from the value. */
    public Condition<T> ne(V value) {
        return Condition.compare(this, "ne", value);
    }

    /** Field is strictly greater than {@code value}. */
    public Condition<T> gt(V value) {
        return Condition.compare(this, "gt", value);
    }

    /** Field is greater than or equal to {@code value}. */
    public Condition<T> ge(V value) {
        return Condition.compare(this, "ge", value);
    }

    /** Field is strictly less than {@code value}. */
    public Condition<T> lt(V value) {
        return Condition.compare(this, "lt", value);
    }

    /** Field is less than or equal to {@code value}. */
    public Condition<T> le(V value) {
        return Condition.compare(this, "le", value);
    }

    /** The optional field has no value. */
    public Condition<T> isAbsent() {
        return Condition.compare(this, "eq", null);
    }

    @Override
    public String toString() {
        return owner.getSimpleName() + "." + name;
    }
}
