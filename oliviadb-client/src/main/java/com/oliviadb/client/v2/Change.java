// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A cell of a patch: leave the field, set it, or clear it (an optional field only).
 *
 * @param <T> the field's type
 */
public sealed interface Change<T> {
    record Keep<T>() implements Change<T> {}

    record Set<T>(T value) implements Change<T> {}

    record Clear<T>() implements Change<T> {}

    static <T> Change<T> keep() {
        return new Keep<>();
    }

    static <T> Change<T> set(T value) {
        return new Set<>(value);
    }

    static <T> Change<T> clear() {
        return new Clear<>();
    }
}
