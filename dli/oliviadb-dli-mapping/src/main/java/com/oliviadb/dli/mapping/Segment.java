// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A record type that maps one segment type of a DBD. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Segment {
    /** The segment name (SEGM NAME=). */
    String name();

    /** The DBD name. */
    String database() default "";

    /** The segment's length (BYTES=, the maximum for variable-length segments); 0: the end of the last field. */
    int length() default 0;

    /** The parent segment's record type, {@code Void.class} for a root. */
    Class<?> parent() default Void.class;
}
