// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A cell of a patch: leave the field, set it, or clear it (an optional field only).
 *
 * @param <T> the field's type
 */
public sealed interface Change<T> {
    /** Leave the field unchanged on update. */
    record Keep<T>() implements Change<T> {}

    /** Set the field to {@code value} on update. */
    record Set<T>(T value) implements Change<T> {}

    /** Clear an optional field ({@code null}) on update. */
    record Clear<T>() implements Change<T> {}

    /** Returns a {@link Keep} patch cell leaving the field untouched. */
    static <T> Change<T> keep() {
        return new Keep<>();
    }

    /** Returns a {@link Set} patch cell updating the field to {@code value}. */
    static <T> Change<T> set(T value) {
        return new Set<>(value);
    }

    /** Returns a {@link Clear} patch cell removing an optional field's value. */
    static <T> Change<T> clear() {
        return new Clear<>();
    }
}
