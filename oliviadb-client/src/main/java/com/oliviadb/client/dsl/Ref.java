// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A reference field ({@code ref T}): the target's levels below where the reference starts, as the
 * network API shows them ({@code ""}: none).
 *
 * @param <T> the model of the target
 */
public record Ref<T>(String text) {
    public boolean isNone() {
        return text.isEmpty();
    }
}
