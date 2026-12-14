// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.testcontainers.OliviaDbContainer;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Verifies Spring Boot {@code @ServiceConnection} discovery via {@code META-INF/spring.factories}
 * ({@link OliviaDbContainerConnectionDetailsFactory}) and {@link OliviaDbConnectionDetails} wiring
 * in {@link OliviaDbClientAutoConfiguration} against a live OliviaDB server (OliviaDB/oliviadb#119).
 */
class ServiceConnectionTest {

    /**
     * An {@link OliviaDbContainer} subclass backed by the already-running {@code test-server.sh}
     * server so {@code @ServiceConnection} discovery and auto-configuration run against a live
     * server without requiring Docker in the local build.
     */
    static final class LiveServerContainer extends OliviaDbContainer {
        LiveServerContainer() {
            super("ghcr.io/oliviadb/oliviadb:0.5.0");
            withKey("sdk-agent", Map.of());
        }

        @Override
        public String getDockerImageName() {
            return "ghcr.io/oliviadb/oliviadb:0.5.0";
        }

        @Override
        public boolean isRunning() {
            return true;
        }

        @Override
        public void start() {
            // Live test-server.sh process is already running.
        }

        @Override
        public void stop() {
            // Managed by test-server.sh exit trap.
        }

        @Override
        public URI httpUri() {
            return URI.create(System.getenv("OLIVIADB_SERVER_URL"));
        }

        @Override
        public String nativeHost() {
            String addr = System.getenv("OLIVIADB_NATIVE_ADDR");
            return addr.substring(0, addr.lastIndexOf(':'));
        }

        @Override
        public int nativePort() {
            String addr = System.getenv("OLIVIADB_NATIVE_ADDR");
            return Integer.parseInt(addr.substring(addr.lastIndexOf(':') + 1));
        }

        @Override
        public String defaultKey() {
            return System.getenv("OLIVIADB_API_KEY");
        }

        @Override
        public Path caFile() {
            return Path.of(System.getenv("OLIVIADB_CA_FILE"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class App {}

    @Nested
    @SpringBootTest(classes = App.class)
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    class FieldServiceConnection {
        @ServiceConnection
        static final OliviaDbContainer oliviaDb = new LiveServerContainer();

        @Autowired
        OliviaDbConnectionDetails connectionDetails;

        @Autowired
        OliviaDbClient httpClient;

        @Autowired
        NativePool nativePool;

        @Autowired
        Db db;

        @Autowired
        AggregateTemplate<?> template;

        @Autowired
        AggregateTransactionManager transactionManager;

        @Autowired
        OliviaDbClientHealthIndicator health;

        @Test
        void serviceConnectionWiresBothTransportsWithoutProperties() {
            assertThat(connectionDetails.getUrl()).isEqualTo(System.getenv("OLIVIADB_SERVER_URL"));
            assertThat(connectionDetails.getNativeAddress()).isEqualTo(System.getenv("OLIVIADB_NATIVE_ADDR"));
            assertThat(connectionDetails.getApiKey()).isEqualTo(System.getenv("OLIVIADB_API_KEY"));
            assertThat(connectionDetails.getCaFile()).isEqualTo(Path.of(System.getenv("OLIVIADB_CA_FILE")));
            assertThat(nativePool.open()).isEqualTo(1);
            assertThat(db).isNotNull();
            assertThat(template).isNotNull();
            assertThat(transactionManager).isNotNull();
            assertThat(health.health(true).getStatus()).isEqualTo(Status.UP);
            assertThat(httpClient.catalog().path("aggregates").isArray()).isTrue();
        }
    }

    @Nested
    @SpringBootTest(classes = {App.class, BeanServiceConnection.Containers.class})
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
    class BeanServiceConnection {
        @TestConfiguration(proxyBeanMethods = false)
        static class Containers {
            @Bean
            @ServiceConnection
            OliviaDbContainer oliviaDbContainer() {
                return new LiveServerContainer();
            }
        }

        @Autowired
        OliviaDbConnectionDetails connectionDetails;

        @Autowired
        OliviaDbClientHealthIndicator health;

        @Test
        void beanServiceConnectionWiresClientAutomatically() {
            assertThat(connectionDetails.getNativeAddress()).isEqualTo(System.getenv("OLIVIADB_NATIVE_ADDR"));
            assertThat(health.health(true).getStatus()).isEqualTo(Status.UP);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void httpOnlyConnectionDetailsWorksWithoutNativePool() {
        new ApplicationContextRunner()
                .withUserConfiguration(App.class)
                .withBean(OliviaDbConnectionDetails.class, () -> new OliviaDbConnectionDetails() {
                    @Override
                    public String getUrl() {
                        return System.getenv("OLIVIADB_SERVER_URL");
                    }

                    @Override
                    public String getApiKey() {
                        return System.getenv("OLIVIADB_API_KEY");
                    }

                    @Override
                    public Path getCaFile() {
                        return Path.of(System.getenv("OLIVIADB_CA_FILE"));
                    }
                })
                .run(ctx -> {
                    assertThat(ctx)
                            .hasNotFailed()
                            .hasSingleBean(OliviaDbClient.class)
                            .hasSingleBean(Db.class);
                    assertThat(ctx.getBeanProvider(NativeTransport.class).getIfAvailable())
                            .isNull();
                    assertThat(ctx.getBean(OliviaDbClientHealthIndicator.class)
                                    .health()
                                    .getStatus())
                            .isEqualTo(Status.UP);
                });
    }
}
