// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A {@code put} the profile grants on a collection: it grants the insert and an update that may
 * change every field a new node sets, and the type has a unique key (OliviaDB/oliviadb#115). Generated
 * code implements it on a collection only then, so a {@code put} the profile cannot do does not
 * compile.
 */
public interface CanPut {}
