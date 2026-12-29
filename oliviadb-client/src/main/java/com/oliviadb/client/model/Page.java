// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.oliviadb.client.v2.Cursor;
import com.oliviadb.client.v2.Version;
import java.util.List;

/**
 * One page of a listing.
 *
 * @param items the entities, tracked at this page's version
 * @param cursor where the listing goes on; null after the last page
 * @param oneState whether everything read up to and including this page came from one state
 * @param version the version the page was read at
 * @param <T> the listed class
 */
public record Page<T>(List<T> items, Cursor cursor, boolean oneState, Version version) {
    /** Returns {@code true} when another page may follow ({@link #cursor()} is present). */
    public boolean hasMore() {
        return cursor != null;
    }
}
