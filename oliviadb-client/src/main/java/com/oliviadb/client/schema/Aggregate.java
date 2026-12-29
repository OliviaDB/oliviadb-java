// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class or record as the root type of an aggregate (code-first schemas: the class is
 * written as {@code aggregate NAME { ... }} in the {@code .olv} text). Its {@link Key} components
 * are the key, its {@link Field} components the fields.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Aggregate {
    /** The aggregate's name; the class's simple name when empty. */
    String name() default "";

    /** The root type's name when it is not the aggregate's ({@code root NAME}). */
    String root() default "";

    /** No key: records keep the order they were inserted in. */
    boolean ordered() default false;

    /** Duplicate root keys are allowed. */
    boolean duplicate() default false;

    /** The field of a {@code variant on}: the type is sealed and its permitted subclasses are the cases. */
    String discriminator() default "";

    /** The discriminator's field number; 0 for none. */
    int discriminatorNumber() default 0;

    /** {@code subject KEY}: personal data sealed per data subject; empty for none. */
    String subject() default "";

    /** {@code history DURATION} such as {@code "7y"}; empty for none. */
    String history() default "";

    /** {@code removed NAME}: fields gone on purpose (needed when the same change adds a field). */
    String[] removed() default {};

    /** What a 404 of a node of this type becomes in the model: a constructor from {@code Refusal}. */
    Class<? extends RuntimeException> notFound() default RuntimeException.class;

    /** What a 409 {@code exists} of an insert becomes in the model. */
    Class<? extends RuntimeException> alreadyExists() default RuntimeException.class;
}
