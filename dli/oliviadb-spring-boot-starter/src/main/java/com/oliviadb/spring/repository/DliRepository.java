// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A repository interface over one segment type, through a PSB's PCB. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface DliRepository {
    /** The PSB the repository's calls are made with. */
    String psb();

    /** The database PCB (1-based, in PSB order). */
    int pcb() default 1;
}
