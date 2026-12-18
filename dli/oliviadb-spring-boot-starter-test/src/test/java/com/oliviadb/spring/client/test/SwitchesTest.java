// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.spring.OliviaDbAutoConfiguration;
import com.oliviadb.spring.OliviaDbTransactionManager;
import com.oliviadb.spring.client.AggregateTransactionManager;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import com.oliviadb.spring.client.OliviaDbClientMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.TransactionManager;

/**
 * The health indicators follow Spring Boot's switches for health indicators: {@code
 * management.health.<key>.enabled} for one, {@code management.health.defaults.enabled} for all
 * (Spring Boot reference, Actuator, Endpoints, "Disabling Auto-configured Health Indicators",
 * https://docs.spring.io/spring-boot/reference/actuator/endpoints.html). The keys are {@code
 * oliviadb} (the DL/I system) and {@code oliviadb-client} (the typed client's server). No server is
 * contacted: the beans are only created.
 */
class SwitchesTest {
    @TempDir
    Path dir;

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(OliviaDbAutoConfiguration.class, OliviaDbClientAutoConfiguration.class))
                .withPropertyValues(
                        "oliviadb.data-dir=" + dir.resolve("store"),
                        "oliviadb.client.url=https://localhost:9",
                        "oliviadb.client.api-key=change-me");
    }

    @Test
    void healthIndicatorsOnByDefault() {
        runner().run(ctx -> {
            assertThat(ctx).hasBean("oliviaDbHealthIndicator");
            assertThat(ctx).hasBean("oliviaDbClientHealthIndicator");
        });
    }

    @Test
    void eachHealthIndicatorOffByItsKey() {
        runner().withPropertyValues("management.health.oliviadb.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean("oliviaDbHealthIndicator");
            assertThat(ctx).hasBean("oliviaDbClientHealthIndicator");
        });
        runner().withPropertyValues("management.health.oliviadb-client.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).hasBean("oliviaDbHealthIndicator");
                    assertThat(ctx).doesNotHaveBean("oliviaDbClientHealthIndicator");
                });
    }

    @Test
    void healthIndicatorsOffByDefaults() {
        runner().withPropertyValues("management.health.defaults.enabled=false").run(ctx -> {
            assertThat(ctx).doesNotHaveBean("oliviaDbHealthIndicator");
            assertThat(ctx).doesNotHaveBean("oliviaDbClientHealthIndicator");
        });
    }

    /**
     * DL/I in process and the typed client in one application: the typed client's manager is the
     * primary one since 0.6 (OliviaDB/oliviadb#260), and {@code
     * oliviadb.client.primary-transaction-manager=dli} keeps the DL/I one, the bean named {@code
     * transactionManager} that an unqualified {@code @Transactional}
     * uses (Spring Framework reference, Data Access, "Multiple Transaction Managers with
     * {@code @Transactional}": "The default ... target bean name, transactionManager, is still used
     * if no specifically qualified TransactionManager bean is found",
     * https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html)
     * and the one injected by type (primary); the typed client's manager is there under its name,
     * {@code @Transactional("aggregateTransactionManager")}, whichever configuration ran first.
     */
    @Test
    void bothManagersAndTheAggregateOneIsPrimaryUnlessTheDliOneIsAsked() {
        runner().run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(TransactionManager.class)).isInstanceOf(AggregateTransactionManager.class);
            assertThat(ctx.getBean("transactionManager")).isInstanceOf(OliviaDbTransactionManager.class);
        });
        runner().withPropertyValues("oliviadb.client.primary-transaction-manager=dli")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(TransactionManager.class)).isInstanceOf(OliviaDbTransactionManager.class);
                    assertThat(ctx.getBean("aggregateTransactionManager"))
                            .isInstanceOf(AggregateTransactionManager.class);
                });
        new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(OliviaDbClientAutoConfiguration.class, OliviaDbAutoConfiguration.class))
                .withPropertyValues(
                        "oliviadb.data-dir=" + dir.resolve("store2"),
                        "oliviadb.client.url=https://localhost:9",
                        "oliviadb.client.api-key=change-me")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasBean("transactionManager");
                    assertThat(ctx.getBean("transactionManager")).isInstanceOf(OliviaDbTransactionManager.class);
                });
    }

    /** Spring Boot's own metrics configuration: the registry it makes, as an application has it. */
    private ApplicationContextRunner withBootMetrics() {
        return runner().withConfiguration(AutoConfigurations.of(
                org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration.class,
                org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration.class,
                org.springframework.boot.micrometer.metrics.autoconfigure.export.simple
                        .SimpleMetricsExportAutoConfiguration.class));
    }

    /** The meters bind to the registry Spring Boot configures (no registry bean of the application's). */
    @Test
    void metricsOnTheRegistryBootMakes() {
        withBootMetrics().run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("oliviaDbClientMetrics");
            assertThat(ctx).hasBean("oliviaDbMetrics");
            ctx.getBean(OliviaDbClientMetrics.class).request("read", "ok", 1000);
            assertThat(ctx.getBean(MeterRegistry.class)
                            .find("oliviadb.client.requests")
                            .timers())
                    .hasSize(1);
        });
    }

    /**
     * Off by Spring Boot's per-meter property {@code management.metrics.enable.<prefix>=false}
     * (Spring Boot reference, Actuator, Metrics, "Per-meter Properties",
     * https://docs.spring.io/spring-boot/reference/actuator/metrics.html).
     */
    @Test
    void metricsOffByPrefix() {
        withBootMetrics()
                .withPropertyValues("management.metrics.enable.oliviadb.client=false")
                .run(ctx -> {
                    ctx.getBean(OliviaDbClientMetrics.class).request("read", "ok", 1000);
                    assertThat(ctx.getBean(MeterRegistry.class)
                                    .find("oliviadb.client.requests")
                                    .timers())
                            .isEmpty();
                });
    }
}
