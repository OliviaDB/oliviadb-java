// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * An update the profile grants, and what it may change.
 *
 * @param <X> the patch of the type under the profile
 */
public interface CanUpdate<X extends Patch> {
    /** An empty patch. */
    X patch();
}
