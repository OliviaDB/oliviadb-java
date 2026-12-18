// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.client.AggregateTransactionManager;
import com.oliviadb.spring.client.OliviaDbClientHealthIndicator;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class StarterContextTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Application.class)
            .withPropertyValues("management.endpoints.jmx.exposure.include=health");

    @Test
    void starterIsIdleWithoutSettings() {
        context.run(app -> {
            assertThat(app).hasNotFailed();
            assertThat(app).doesNotHaveBean(Db.class).doesNotHaveBean(NativeClient.class);
        });
    }

    /** The DL/I dependency is optional (OliviaDB/oliviadb#274): without its classes the DL/I beans are
     *  skipped, the aggregate client still starts. */
    @Test
    void theAggregateClientStartsWithoutTheDliEngineOnTheClasspath() {
        context.withClassLoader(new org.springframework.boot.test.context.FilteredClassLoader("com.oliviadb.dli"))
                .withPropertyValues(
                        "oliviadb.data-dir=/nonexistent",
                        "oliviadb.client.url=http://localhost:9",
                        "oliviadb.client.api-key=fixture")
                .run(app -> assertThat(app)
                        .hasNotFailed()
                        .hasSingleBean(OliviaDbClient.class)
                        .doesNotHaveBean(DliTemplate.class));
    }

    @Test
    void blankNativeAddressDoesNotActivateNativeMode() {
        context.withPropertyValues(
                        "oliviadb.client.url=http://localhost:9",
                        "oliviadb.client.native-address=${OLIVIADB_TEST_UNSET_NATIVE:}",
                        "oliviadb.client.api-key=fixture")
                .run(app -> {
                    assertThat(app)
                            .hasNotFailed()
                            .hasSingleBean(OliviaDbClient.class)
                            .hasSingleBean(Db.class);
                    assertThat(app).doesNotHaveBean(NativePool.class).doesNotHaveBean(NativeClient.class);
                });
    }

    @Test
    void blankCaAndUrlAreUnset() {
        context.withPropertyValues(
                        "oliviadb.client.url=https://localhost:9",
                        "oliviadb.client.ca-file=",
                        "oliviadb.client.api-key=fixture")
                .run(app -> assertThat(app).hasNotFailed().hasSingleBean(OliviaDbClient.class));
        context.withPropertyValues("oliviadb.client.url=", "oliviadb.client.native-address= ")
                .run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(Db.class));
    }

    @Test
    void httpHealthRejectsWrongCredentialsEvenWhenTheServerIsReady() throws Exception {
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/readyz", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.createContext("/v1/data/catalog", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(401, -1);
            }
        });
        server.start();
        try {
            context.withPropertyValues(
                            "oliviadb.client.url=http://127.0.0.1:"
                                    + server.getAddress().getPort(),
                            "oliviadb.client.api-key=invalid-fixture-key")
                    .run(app -> assertThat(app.getBean(OliviaDbClientHealthIndicator.class)
                                    .health()
                                    .getStatus())
                            .isEqualTo(Status.DOWN));
            assertThat(requests).hasValue(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void lazyNativeStartupDoesNotNeedAnAvailableServer() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        context.withPropertyValues(
                        "oliviadb.client.native-address=127.0.0.1:" + port,
                        "oliviadb.client.connect-on-start=false",
                        "management.endpoint.health.probes.enabled=true")
                .run(app -> {
                    assertThat(app).hasNotFailed().hasSingleBean(NativePool.class);
                    assertThat(app.getBean(NativePool.class).open()).isZero();
                    assertThat(app.getBean(OliviaDbClientHealthIndicator.class)
                                    .health()
                                    .getStatus())
                            .isEqualTo(Status.DOWN);
                    HealthEndpointGroups groups = app.getBean(HealthEndpointGroups.class);
                    assertThat(groups.get("readiness").isMember("readinessState"))
                            .isTrue();
                    assertThat(groups.get("readiness").isMember("oliviaDbClient"))
                            .isTrue();
                    assertThat(groups.get("liveness").isMember("oliviaDbClient"))
                            .isFalse();
                });
    }

    @Test
    void explicitlyConfiguredReadinessMembershipWins() {
        context.withPropertyValues(
                        "oliviadb.client.url=http://localhost:9",
                        "oliviadb.client.api-key=fixture",
                        "management.endpoint.health.probes.enabled=true",
                        "management.endpoint.health.group.readiness.include=readinessState")
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    HealthEndpointGroups groups = app.getBean(HealthEndpointGroups.class);
                    assertThat(groups.get("readiness").isMember("oliviaDbClient"))
                            .isFalse();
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
                    assertThat(app).hasSingleBean(NativePool.class).hasSingleBean(Db.class);
                    assertThat(app.getBean(NativePool.class).open()).isEqualTo(1);
                    assertThat(app).hasSingleBean(AggregateTransactionManager.class);
                    assertThat(app).doesNotHaveBean(OliviaDbClient.class);
                });
    }
}
