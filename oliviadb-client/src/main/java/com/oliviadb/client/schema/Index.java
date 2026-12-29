// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** An index on the annotated type: {@code index NAME on PATH(FIELD [desc], ...) [unique] [async]}. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Repeatable(Indexes.class)
public @interface Index {
    /** Unique index name within the schema. */
    String name();

    /** The fields or key parts, each optionally followed by {@code " desc"}. */
    String[] fields();

    /** Whether the index enforces uniqueness across indexed nodes (default {@code false}). */
    boolean unique() default false;

    /** Brought up to date after the commit instead of in it. */
    boolean async() default false;

    /** What a 409 {@code unique-index} of this index becomes in the model: a constructor from {@code Refusal}. */
    Class<? extends RuntimeException> raises() default RuntimeException.class;
}
