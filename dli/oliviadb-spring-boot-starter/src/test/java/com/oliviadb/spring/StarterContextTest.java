// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.client.AggregateTransactionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class StarterContextTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {}

    private final ApplicationContextRunner context =
            new ApplicationContextRunner().withUserConfiguration(Application.class);

    @Test
    void starterIsIdleWithoutSettings() {
        context.run(app -> {
            assertThat(app).hasNotFailed();
            assertThat(app).doesNotHaveBean(Db.class).doesNotHaveBean(NativeClient.class);
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void configuredNativeContextLoads() {
        context.withPropertyValues(
                        "oliviadb.client.native-address=" + System.getenv("OLIVIADB_NATIVE_ADDR"),
                        "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                        "oliviadb.client.ca-file=" + System.getenv("OLIVIADB_CA_FILE"))
                .run(app -> {
                    assertThat(app).hasSingleBean(NativeClient.class).hasSingleBean(Db.class);
                    assertThat(app).hasSingleBean(AggregateTransactionManager.class);
                    assertThat(app).doesNotHaveBean(OliviaDbClient.class);
                });
    }
}
