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

    /** Length of the field in bytes. */
    int length();

    /** Wire encoding of the field in the segment buffer (default {@link FieldType#CHAR}). */
    FieldType type() default FieldType.CHAR;

    /** Decimal places (PIC 9V99: 2). */
    int scale() default 0;

    /** Numeric types: whether the value has a sign (PIC S9...). */
    boolean signed() default true;

    /**
     * ZONED with a sign: SIGN IS LEADING without SEPARATE, the sign is in the zone of the first byte instead of
     * the last.
     */
    boolean signLeading() default false;

    /**
     * ZONED with SIGN ... SEPARATE: the sign is a {@code +} or {@code -} of its own, the first byte when
     * {@link #signLeading()}, else the last. {@code length} counts that byte.
     */
    boolean signSeparate() default false;

    /**
     * BINARY of USAGE COMP-5: in the machine's byte order, little-endian in the ASCII runtimes (as GnuCOBOL stores
     * it on x86-64 and Arm), big-endian in EBCDIC.
     */
    boolean nativeOrder() default false;
}
