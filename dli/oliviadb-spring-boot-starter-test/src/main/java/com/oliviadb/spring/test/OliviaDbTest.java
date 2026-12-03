// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextCustomizerFactories;
import org.springframework.transaction.annotation.Transactional;

/**
 * A Spring Boot test over an OliviaDB store of its own: {@code oliviadb.data-dir} is a fresh
 * temporary directory per application context (without sync per commit), the DBD/PSB
 * library is {@code oliviadb.library} (default {@code classpath:dli/}), and each test method
 * runs in a transaction that is rolled back: its DL/I updates are discarded (the
 * programs end abnormally). Use {@code @Transactional(propagation = NOT_SUPPORTED)} on a
 * test that manages its own units of work.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@SpringBootTest
@Transactional
@ContextCustomizerFactories(OliviaDbTestContextCustomizerFactory.class)
public @interface OliviaDbTest {}
