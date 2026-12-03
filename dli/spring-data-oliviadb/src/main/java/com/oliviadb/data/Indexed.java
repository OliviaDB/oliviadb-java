// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A root property with a secondary index whose source and target are the root segment:
 * derived queries on it read in the index's sequence (a PCB with {@code PROCSEQ=index}) and
 * qualify on the index's search field.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.PARAMETER, ElementType.METHOD})
public @interface Indexed {
    /** The secondary index database (its DBD name), used as PROCSEQ. */
    String index();

    /** The search field (XDFLD NAME=) of the indexed segment. */
    String field();
}
