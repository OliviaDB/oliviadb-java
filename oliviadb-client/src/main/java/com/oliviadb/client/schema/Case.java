// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A case of a {@code variant on}: a permitted subclass of a sealed {@code @Aggregate} or {@code @Child} type with a
 * {@code discriminator}. Repeated on one class, its members share the class's fields. */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Repeatable(Cases.class)
public @interface Case {
    /** The enum member. */
    String name();

    /** Its stored code. */
    String code();
}
