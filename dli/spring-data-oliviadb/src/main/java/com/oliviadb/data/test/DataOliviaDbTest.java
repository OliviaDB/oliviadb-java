// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.autoconfigure.OverrideAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTestContextBootstrapper;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * A test of the repositories and the {@code AggregateTemplate} only (OliviaDB/oliviadb#327), as {@code
 * @DataJpaTest} is for JPA: the application's {@code @SpringBootConfiguration} is found, its
 * {@code @EnableAggregateRepositories} registers the repositories, the OliviaDB client, its Jackson module,
 * the exception translation, the transaction manager and the generated mappings of {@code
 * oliviadb.client.db-class} are configured, with {@code oliviadb.model.schema} the model's {@code EntityDb},
 * its transaction manager and the application's model repositories, and nothing else is: no controllers, services or other
 * {@code @Component}s (add the ones the test needs with {@code @Import} or {@code includeFilters}).
 *
 * <p>The database is the one {@code oliviadb.client.*} names: in a test, a container with {@code
 * @ServiceConnection} ({@code OliviaDbContainer}) or {@code oliviadb-server --ephemeral}. The test
 * does not roll back by itself: a transaction of the aggregate transaction manager sends its operations
 * when it commits, so a rollback only means "never sent", which hides what a repository reads back. Give
 * each test its own tenant ({@code OliviaDbContainer.freshTenant}) or its own keys.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@BootstrapWith(SpringBootTestContextBootstrapper.class)
@ExtendWith(SpringExtension.class)
@OverrideAutoConfiguration(enabled = false)
@TypeExcludeFilters(DataOliviaDbTypeExcludeFilter.class)
@AutoConfigureDataOliviaDb
public @interface DataOliviaDbTest {
    /** Whether the {@code @Component}s of the scan are left out (the default); {@code false}: all stay. */
    boolean useDefaultFilters() default true;

    /** Types the slice keeps besides the (none) it keeps by default. */
    Filter[] includeFilters() default {};

    /** Types the slice leaves out as well. */
    Filter[] excludeFilters() default {};
}
