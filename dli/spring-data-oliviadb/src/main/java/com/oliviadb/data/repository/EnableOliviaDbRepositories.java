// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository;

import com.oliviadb.data.repository.config.OliviaDbRepositoriesRegistrar;
import com.oliviadb.data.repository.support.OliviaDbRepositoryFactoryBean;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.beans.factory.support.BeanNameGenerator;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Import;
import org.springframework.data.repository.config.BootstrapMode;
import org.springframework.data.repository.config.DefaultRepositoryBaseClass;
import org.springframework.data.repository.core.support.RepositoryFragmentsContributor;
import org.springframework.data.repository.query.QueryLookupStrategy;

/** Create Spring Data repositories for the OliviaDB repository interfaces in these packages (default: the annotated class's). */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@Import(OliviaDbRepositoriesRegistrar.class)
public @interface EnableOliviaDbRepositories {
    /** Alias for {@link #basePackages()}. */
    String[] value() default {};

    /** Base packages scanned for Spring Data OliviaDB repository interfaces. */
    String[] basePackages() default {};

    /** Type-safe alternative to {@link #basePackages()} specifying packages via marker classes. */
    Class<?>[] basePackageClasses() default {};

    /** Component-scan include filters narrowing repository discovery. */
    Filter[] includeFilters() default {};

    /** Component-scan exclude filters skipping matched interfaces. */
    Filter[] excludeFilters() default {};

    /** Postfix used to locate custom repository fragment implementations (default {@code "Impl"}). */
    String repositoryImplementationPostfix() default "Impl";

    /** Location of named queries properties file, or empty to use the default. */
    String namedQueriesLocation() default "";

    /** Strategy used to resolve repository query methods (default {@link QueryLookupStrategy.Key#CREATE_IF_NOT_FOUND}). */
    QueryLookupStrategy.Key queryLookupStrategy() default QueryLookupStrategy.Key.CREATE_IF_NOT_FOUND;

    /** {@link org.springframework.beans.factory.FactoryBean} class creating repository proxies. */
    Class<?> repositoryFactoryBeanClass() default OliviaDbRepositoryFactoryBean.class;

    /** Custom repository base class overriding {@code SimpleOliviaDbRepository}. */
    Class<?> repositoryBaseClass() default DefaultRepositoryBaseClass.class;

    /** Custom contributor supplying additional repository fragments. */
    Class<? extends RepositoryFragmentsContributor> fragmentsContributor() default RepositoryFragmentsContributor.class;

    /** Custom {@link BeanNameGenerator} for discovered repository beans. */
    Class<? extends BeanNameGenerator> nameGenerator() default BeanNameGenerator.class;

    /** Whether nested repository interfaces inside other classes should be registered (default {@code false}). */
    boolean considerNestedRepositories() default false;

    /** Repository bootstrap mode controlling eager vs deferred initialization (default {@link BootstrapMode#DEFAULT}). */
    BootstrapMode bootstrapMode() default BootstrapMode.DEFAULT;
}
