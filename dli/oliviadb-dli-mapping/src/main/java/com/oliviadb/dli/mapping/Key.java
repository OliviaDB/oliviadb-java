// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The segment's sequence (key) field; {@code value}: its DBD FIELD name when the component's
 * {@link Field#name()} is another (a copybook item), used in qualified SSAs. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
public @interface Key {
    /** Explicit DBD {@code FIELD} name when different from {@link Field#name()}, or empty to reuse it. */
    String value() default "";
}
