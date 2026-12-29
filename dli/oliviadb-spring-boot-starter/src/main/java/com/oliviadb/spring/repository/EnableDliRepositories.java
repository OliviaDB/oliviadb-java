// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;

/** Create beans for the {@link DliRepository} interfaces in these packages (default: the annotated class's). */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(DliRepositoriesRegistrar.class)
public @interface EnableDliRepositories {
    /** Base packages scanned for {@link DliCrudRepository} interfaces (defaults to the annotated class's package). */
    String[] basePackages() default {};
}
