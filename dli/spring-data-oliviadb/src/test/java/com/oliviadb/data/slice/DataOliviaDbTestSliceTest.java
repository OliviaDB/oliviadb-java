// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.slice;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.data.aggregate.genpkg.ShopRepositories;
import com.oliviadb.data.test.DataOliviaDbTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.test.context.TestPropertySource;

/**
 * OliviaDB/oliviadb#327: {@code @DataOliviaDbTest} loads the data layer (the generated mappings of the
 * {@code db-class}, the client's beans) and leaves the application's other components out, as the Spring
 * Boot slices do. The expected behaviour is that of {@code @DataJpaTest}'s documentation: the
 * {@code @Component}s of the scan are not part of the slice; auto-configuration is limited to the slice's.
 */
@DataOliviaDbTest
@TestPropertySource(
        properties = {
            "oliviadb.client.db-class=com.oliviadb.data.aggregate.genpkg.GenDb",
            "oliviadb.client.url=http://127.0.0.1:1",
            "oliviadb.client.api-key=test"
        })
class DataOliviaDbTestSliceTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    // what @SpringBootApplication scans with: the slice's TypeExcludeFilter takes part
    @ComponentScan(
            basePackageClasses = DataOliviaDbTestSliceTest.class,
            excludeFilters = @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class))
    static class App {
        @Bean
        String marker() {
            return "kept";
        }
    }

    /** A component of the application: not part of the slice. */
    @Service
    static class BusinessService {}

    @Component
    static class Helper {}

    @Autowired
    ApplicationContext context;

    @Test
    void theGeneratedMappingsOfTheDbClassAreThere() {
        assertThat(context.getBeansOfType(ShopRepositories.class)).hasSize(1);
        assertThat(context.containsBean("shelfMapping")).isTrue();
    }

    @Test
    void otherComponentsAreNotLoaded() {
        assertThat(context.getBeansOfType(BusinessService.class)).isEmpty();
        assertThat(context.getBeansOfType(Helper.class)).isEmpty();
    }

    // OliviaDB/oliviadb#573: spring-boot-starter-actuator is on this module's test class path, so the
    // slice's context only starts when the readiness configuration does not need the actuator's
    // HealthEndpointProperties (a slice does not load the actuator's auto-configurations).
    @Test
    void theSliceStartsWithTheActuatorOnTheClassPath() {
        assertThat(context.containsBean("oliviaDbReadiness")).isTrue();
    }

    @Test
    void theConfigurationClassItselfStays() {
        assertThat(context.getBean("marker")).isEqualTo("kept");
    }

    @Test
    void theAutoConfigurationOfTheDliStoreIsNotImported() {
        // the slice lists the aggregate client's auto-configurations only, not the DL/I store's
        assertThat(context.getBeansOfType(com.oliviadb.spring.DliTemplate.class))
                .isEmpty();
    }
}
