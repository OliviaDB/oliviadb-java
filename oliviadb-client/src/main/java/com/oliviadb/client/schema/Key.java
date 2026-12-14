// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A key part of the record, in the order of the declaration. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Key {
    /** The schema type, such as {@code "string(12)"}; inferred only for the types {@link Field#type()} lists. */
    String type() default "";

    /** Sorts this part in descending order. */
    boolean desc() default false;
}
