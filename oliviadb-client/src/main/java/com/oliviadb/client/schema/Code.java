// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The stored code of an enum constant ({@code name = "code"} of the schema's enum). The member's name is the constant's
 * name, or what {@code Wire.wire()} answers for an enum that implements it.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Code {
    /** Stored wire code string for this enum member. */
    String value();
}
