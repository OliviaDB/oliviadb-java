// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * A value the profile shows masked ({@code pii masked}, {@code mask}): display text the server made.
 * It is never a value of the plain type and cannot be written back.
 */
public record Masked(@JsonValue String display) {
    @Override
    public String toString() {
        return display;
    }
}
