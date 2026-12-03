// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A collection of an aggregate's dependent segments: a {@code List} of a {@code @Segment} type
 * whose parent is the owning segment type. Read lazily from the same database record (the
 * children follow their parent in hierarchic sequence), written with the aggregate.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
public @interface Child {}
