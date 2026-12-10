// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A generated enum whose members have a stored code: {@code OPEN("open", "O")}. The runtime
 * derives the enum's type descriptor from its members, so the codes are written once, in the enum.
 */
public interface Coded extends Wire {
    /** The member's stored value in the schema (the code the database keeps). */
    String code();
}
