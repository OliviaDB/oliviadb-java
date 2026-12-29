// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * An integer field: {@code min}, {@code max} and an exact {@code sum} (a {@link
 * java.math.BigInteger}: a total can exceed a {@code long}).
 *
 * @param <M> the model of the listed nodes
 * @param <T> the value's type ({@code Integer}, {@code Long} or {@code BigInteger})
 */
public final class IntegerField<M, T extends Comparable<? super T>> extends OrderedField<M, T> {
    /** Creates an ordered integer field descriptor with schema {@code name} and {@code type}. */
    public IntegerField(String name, FieldType<?> type) {
        super(name, type);
    }
}
