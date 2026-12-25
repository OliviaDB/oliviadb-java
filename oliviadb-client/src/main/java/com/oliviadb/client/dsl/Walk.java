// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * The nodes of a listing, all pages, with the sign of whether they were one state.
 *
 * @param <T> the model
 */
public interface Walk<T> extends Iterable<T> {
    /**
     * Whether everything read so far by the last iterator, and at its end everything, came from one state
     * (OliviaDB/oliviadb#324).
     *
     * @return false once a page was read without the version of the first
     */
    boolean oneState();
}
