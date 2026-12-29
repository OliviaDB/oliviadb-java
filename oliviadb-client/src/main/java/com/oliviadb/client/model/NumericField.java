// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/**
 * A field the server can add to: {@code tx.increment} takes only these, so adding to text does not compile.
 *
 * @param <T> the class that declares the field
 * @param <V> the field's type
 */
public final class NumericField<T, V> extends Field<T, V> {
    private NumericField(Class<T> owner, String name) {
        super(owner, name);
    }

    /** For the generated metamodel. */
    public static <T, V> NumericField<T, V> of(Class<T> owner, String name) {
        return new NumericField<>(owner, name);
    }
}
