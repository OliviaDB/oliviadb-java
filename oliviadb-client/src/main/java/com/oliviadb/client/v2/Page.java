// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.util.List;

/**
 * One page of a listing.
 *
 * @param items the page's values, or the hits of an index listing
 * @param cursor where the listing goes on; null after the last page. A page may hold no item and still have one
 * @param oneState whether everything the listing read up to and including this page came from one state
 * @param version the version the page was read at
 * @param listing the listing this is a page of
 * @param <T> the item type
 */
public record Page<T>(List<T> items, Cursor cursor, boolean oneState, Version version, Listing<T, ?, ?> listing) {
    /**
     * Whether there is a next page.
     *
     * @return true before the last page
     */
    public boolean hasMore() {
        return cursor != null;
    }
}
