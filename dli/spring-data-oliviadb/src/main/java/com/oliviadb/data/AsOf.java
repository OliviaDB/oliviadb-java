// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A query method parameter (a {@code long}) giving the OliviaDB commit version to read at: the
 * query runs in a read-only program scheduled at that version ({@code oliviadb_schedule_at}),
 * outside the current transaction. Versions come from {@code OliviaDbSystem.versionAt} for
 * databases fed by change capture; versions older than the retained window are refused.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface AsOf {}
