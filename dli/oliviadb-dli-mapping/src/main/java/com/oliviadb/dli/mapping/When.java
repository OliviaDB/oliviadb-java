// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A field of a REDEFINES variant: it holds a value only when the discriminator field
 * (another component, by its {@link Field#name()}) has one of the values (as decoded text,
 * trailing blanks off). Otherwise the component is null and its bytes are not decoded;
 * writing a record whose variant field is set while the discriminator selects another
 * variant is refused.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
public @interface When {
    /** Discriminator field name (matching {@link Field#name()}) selecting this variant. */
    String field();

    /** Decoded trimmed discriminator values under which this variant field is active. */
    String[] values();
}
