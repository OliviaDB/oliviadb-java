// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Beans for {@code oliviadb.data-dir}: the {@link OliviaDbSystem} with the DBD/PSB library and HALDB
 * settings, a {@link DliTemplate}, an {@link OliviaDbTransactionManager}, a health indicator
 * (with spring-boot-health) and call metrics (with Micrometer and a registry, Spring Boot's own
 * included: this configuration runs after Boot's metrics configuration).
 */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
            "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration"
        })
@ConditionalOnClass(name = "com.oliviadb.dli.OliviaDbSystem")
@ConditionalOnProperty(prefix = "oliviadb", name = "data-dir")
@EnableConfigurationProperties(OliviaDbProperties.class)
public class OliviaDbAutoConfiguration {
    /** Opens and configures the {@link OliviaDbSystem} bean from {@code oliviadb.*} properties. */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public OliviaDbSystem oliviaDbSystem(OliviaDbProperties p) throws IOException {
        OliviaDbSystem sys = OliviaDbSystem.open(Path.of(p.getDataDir()), p.isSync());
        try {
            for (var e : p.getRandomizers().entrySet()) {
                // Only OliviaDB's own module can be named here; the installation's own routine is
                // registered through the C ABI (oliviadb_register_randomizer2) or a server's
                // randomizers.
                if (!"OLVHASH1".equals(e.getValue())) {
                    throw new IllegalStateException("oliviadb.randomizers." + e.getKey() + "=" + e.getValue()
                            + ": only OLVHASH1 (OliviaDB's own module) can be registered from the starter");
                }
                sys.registerOlvhash1(e.getKey());
            }
            var res = new PathMatchingResourcePatternResolver();
            String base = p.getLibrary().endsWith("/") ? p.getLibrary() : p.getLibrary() + "/";
            for (String ext : new String[] {"dbd", "psb"}) {
                Resource[] rs = res.getResources(base + "*." + ext);
                Arrays.sort(rs, Comparator.comparing(Resource::getFilename));
                for (Resource r : rs) {
                    sys.define(r.getContentAsString(StandardCharsets.UTF_8));
                }
            }
            if (p.getPartitions() != null) {
                sys.definePartitions(p.getPartitions(), runtime(p));
            }
            if (p.getHaldbControl() != null) {
                sys.haldbControl(p.getHaldbControl());
            }
            if (p.isOnline()) {
                sys.online(true);
            }
        } catch (IOException | RuntimeException e) {
            sys.close();
            throw e;
        }
        return sys;
    }

    static Runtime runtime(OliviaDbProperties p) {
        return Runtime.valueOf(p.getRuntime().toUpperCase());
    }

    /** Creates the {@link DliTemplate} bean using the configured runtime and lock-wait settings. */
    @Bean
    @ConditionalOnMissingBean
    public DliTemplate dliTemplate(OliviaDbSystem sys, OliviaDbProperties p) {
        return new DliTemplate(sys, runtime(p), p);
    }

    /**
     * Primary when it is alone. With the typed client's {@code aggregateTransactionManager} in the
     * same context the aggregate one is primary, unless {@code
     * oliviadb.client.primary-transaction-manager=dli} (OliviaDB/oliviadb#260).
     */
    @Bean
    @Primary
    @ConditionalOnMissingBean(PlatformTransactionManager.class)
    public OliviaDbTransactionManager transactionManager(OliviaDbSystem sys) {
        return new OliviaDbTransactionManager(sys);
    }

    /** Creates the {@link DliExceptionTranslator} bean mapping DL/I errors to Spring {@code DataAccessException}. */
    @Bean
    public DliExceptionTranslator dliExceptionTranslator() {
        return new DliExceptionTranslator();
    }

    /**
     * Off with {@code management.health.oliviadb.enabled=false} or {@code
     * management.health.defaults.enabled=false} (Spring Boot reference, Actuator, Endpoints,
     * "Disabling Auto-configured Health Indicators").
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class Health {
        @Bean
        @ConditionalOnMissingBean(name = "oliviaDbHealthIndicator")
        @ConditionalOnEnabledHealthIndicator("oliviadb")
        OliviaDbHealthIndicator oliviaDbHealthIndicator(OliviaDbProperties p) {
            return new OliviaDbHealthIndicator(p.getDataDir());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class Metrics {
        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        OliviaDbMetrics oliviaDbMetrics(MeterRegistry reg, ObjectProvider<OliviaDbSystem> sys) {
            OliviaDbMetrics m = new OliviaDbMetrics(reg);
            sys.ifAvailable(s -> s.observe(m));
            return m;
        }
    }
}
