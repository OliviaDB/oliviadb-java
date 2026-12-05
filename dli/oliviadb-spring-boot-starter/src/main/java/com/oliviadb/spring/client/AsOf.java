// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Reads as of a version: on a {@code long} (or {@code Long}) parameter of a method of a Spring
 * bean, the reads that {@link AggregateTemplate} makes during the call (and the calls it makes)
 * are made at that version ({@code as_of}, spec {@code sdk-dsl.md}): the data as they were
 * committed then. A null {@code Long} reads the current data. Writes are not affected. The
 * profile must allow {@code as_of}, else the server refuses the read.
 *
 * <pre>{@code
 * public Shelf shelfAt(String id, @AsOf long version) { return aggregates.get(Shelf.key(id)); }
 * }</pre>
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AsOf {}
