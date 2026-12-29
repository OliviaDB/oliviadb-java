// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** A path whose profile lets a transaction check readable, unmasked fields. */
public interface CanCheck<W extends Where> extends CanGet {
    /** Returns a fresh profile-specific {@link Where} builder for transaction precondition checks on this node. */
    W where();
}
