// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A field. Its number (its identity: never reused for another type) may be left out: {@code oliviadb}
 * then keeps it in the schema's {@code .lock} file, and a renamed field says {@link #renamedFrom()}. The type is written out
 * ({@code "string(80)"}, {@code "decimal(18,2)"}, {@code "bytes(16)"}, {@code "ref Branch"}); it is
 * inferred only where Java's type says all of it: {@code boolean}, {@code short}/{@code int}/{@code long}
 * (int16/int32/int64), {@code byte} (int8), {@code double}, {@code LocalDate} (date), {@code Instant}
 * (timestamp) and a Java {@code enum} (members stored under their names).
 *
 * <p>{@link #optional()} (or a {@code java.util.Optional<T>}, {@code OptionalInt}, {@code OptionalLong}
 * or {@code OptionalDouble} component, whose {@code T} then gives the inferred type) declares the
 * field {@code optional}: it may have no value. A key part cannot be optional.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Field {
    /** 0 (the default): not written. */
    int number() default 0;

    /** {@code renamed from}: the field's former names. */
    String[] renamedFrom() default {};

    /** Explicit OliviaDB schema type text (e.g. {@code "string(80)"}, {@code "decimal(18,2)"}), or empty when inferred from the Java type. */
    String type() default "";

    /** Personal data: of class {@link #piiClass()} (class {@code personal} when that is empty). */
    boolean pii() default false;

    /** Personal-data classification name when {@link #pii()} is {@code true} (default {@code "personal"}). */
    String piiClass() default "";

    /** Optional human-readable field label emitted into the schema. */
    String label() default "";

    /** Optional documentation string emitted into the schema. */
    String description() default "";

    /** The field may have no value (the schema language's {@code optional}). */
    boolean optional() default false;
}
