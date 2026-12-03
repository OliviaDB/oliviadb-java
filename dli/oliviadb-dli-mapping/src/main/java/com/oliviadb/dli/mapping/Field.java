// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A record component stored at a fixed place in the segment. Java types: String (CHAR),
 * BigDecimal, long, int, short (numeric types), byte[] (HEX or any type as bytes).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
public @interface Field {
    /** The DBD field name or the copybook item; the component name when empty. */
    String name() default "";

    /** Offset in the segment, 0-based (DBD START= minus 1). */
    int offset();

    int length();

    FieldType type() default FieldType.CHAR;

    /** Decimal places (PIC 9V99: 2). */
    int scale() default 0;

    /** Numeric types: whether the value has a sign (PIC S9...). */
    boolean signed() default true;
}
