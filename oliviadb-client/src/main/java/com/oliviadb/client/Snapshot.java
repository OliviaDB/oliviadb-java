// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

/**
 * {@code snapshot(Snapshot.REQUIRED)} of a listing: every page and total from one state, or the server's
 * {@code OliviaDbException.ForbiddenException} (the profile does not say {@code as_of allowed}). Without it such a profile is read over the
 * data as they change, and {@code oneState} says so (OliviaDB/oliviadb#324).
 */
public enum Snapshot {
    /** Require every page and total to read from one snapshot version; fails with 403 if the profile disallows {@code as_of}. */
    REQUIRED,
    /**
     * Read over the data as they change where the profile cannot read one state: what a listing read does without the
     * option; a total of API 2 asks for {@code REQUIRED} without it.
     */
    ANY
}
