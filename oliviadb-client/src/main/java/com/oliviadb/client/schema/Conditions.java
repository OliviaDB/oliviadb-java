// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** The container of repeated {@link Condition} annotations. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Conditions {
    /** The repeated {@link Condition} annotations declared on the type. */
    Condition[] value();
}
