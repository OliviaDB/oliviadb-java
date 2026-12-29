// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A profile (what one service or agent may do), on any class given to the emitter. Settings and
 * grants are the lines of the schema language ({@code "get Customer/{id}/**"}), written as the
 * language writes them.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Repeatable(Profiles.class)
public @interface Profile {
    /** Unique profile name within the schema. */
    String name();

    /** {@code for service "..."}; empty for none. */
    String service() default "";

    /** {@code for agent "..."}; empty for none (a profile names a service or an agent, not both). */
    String agent() default "";

    /** Optional profile setting lines (e.g. {@code "as_of allowed"}, {@code "idempotency keep 24h"}). */
    String[] settings() default {};

    /** Access grant lines in schema-language syntax (e.g. {@code "get Customer/{id}/**"}). */
    String[] grants();
}
