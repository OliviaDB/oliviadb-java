// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.Objects;

/**
 * Where a listing goes on: the {@code next} of a page, kept as the server gave it (an opaque
 * token, never parsed or changed). {@code db.list(c).after(page.cursor().orElseThrow())} reads
 * the page after {@code page}; the text can be stored and given back later with {@code
 * new Cursor(text)}.
 *
 * @param text the server's token
 */
public record Cursor(String text) {
    /** Validates that cursor {@code text} is non-null. */
    public Cursor {
        Objects.requireNonNull(text, "text");
    }
}
