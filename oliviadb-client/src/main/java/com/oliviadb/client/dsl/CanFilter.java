// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A listing the profile grants and shows at least one stored field of: the generated builder of
 * the conditions of its {@code where} (a field the profile masks is not offered).
 *
 * @param <W> the generated conditions
 */
public interface CanFilter<W extends Where> extends CanList {
    /** Returns a fresh profile-specific {@link Where} builder for filtering this listing. */
    W where();
}
