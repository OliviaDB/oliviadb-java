// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Allows a derived query that has no cheap plan (no condition on the key or an indexed
 * property): it reads every root in hierarchic sequence and filters them. Without it such a
 * query method is refused when the repository is created.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Scan {}
