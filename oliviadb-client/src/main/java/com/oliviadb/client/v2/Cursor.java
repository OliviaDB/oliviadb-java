// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * Where a listing goes on: opaque text, to be stored and given back to {@link Listing#after}.
 *
 * {@snippet :
 * import com.oliviadb.client.v2.Cursor;
 * Cursor next = new Cursor("opaque-token");
 * System.out.println(next.text());
 * }
 *
 * @param text the text
 */
public record Cursor(String text) {
    @Override
    public String toString() {
        return text;
    }
}
