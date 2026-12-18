// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;

/**
 * The auto-configurations of a {@link DataOliviaDbTest} slice: the list is
 * {@code META-INF/spring/com.oliviadb.data.test.AutoConfigureDataOliviaDb.imports}. It can be put on
 * a test of its own to get the same configuration without the filtering of {@code @DataOliviaDbTest}.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@ImportAutoConfiguration
public @interface AutoConfigureDataOliviaDb {}
