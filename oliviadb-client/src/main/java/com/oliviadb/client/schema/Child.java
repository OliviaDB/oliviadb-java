// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a class or record as a child type of {@link #parent()} ({@code child NAME [KEY] ... { }}). */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Child {
    /** The enclosing type, an {@link Aggregate} or another {@code Child}. */
    Class<?> parent();

    /** The type's name; the class's simple name when empty. */
    String name() default "";

    /** No two children of one parent have the same key. */
    boolean unique() default false;

    /** Twins: several children of one parent with the same key (what a keyed child is without {@code unique}). */
    boolean duplicate() default false;

    /** No key: the children keep the order they were inserted in. */
    boolean ordered() default false;

    /** The field of a {@code variant on}: the type is sealed and its permitted subclasses are the cases. */
    String discriminator() default "";

    /** The discriminator's field number; 0 for none. */
    int discriminatorNumber() default 0;

    /** {@code removed NAME}: fields gone on purpose (needed when the same change adds a field). */
    String[] removed() default {};

    /** What a 404 of a node of this type becomes in the model: a constructor from {@code Refusal}. */
    Class<? extends RuntimeException> notFound() default RuntimeException.class;

    /** What a 409 {@code exists} of an insert becomes in the model. */
    Class<? extends RuntimeException> alreadyExists() default RuntimeException.class;
}
