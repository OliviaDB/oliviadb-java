// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.spring.client.OliviaDbClientCustomizer;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Retry hooks of the starter's clients (OliviaDB/oliviadb#111): customizer beans, and the Micrometer counter. */
class RetryMetricsTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Application {
        @Bean
        MeterRegistry registry() {
            return new SimpleMeterRegistry();
        }
    }

    private static HttpServer flaky(AtomicInteger n) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean fail = n.getAndIncrement() < 1;
            byte[] b = (fail ? "{\"status\":503,\"type\":\"unavailable\",\"retryable\":true}" : "{\"ok\":true}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.getResponseHeaders().add("retry-after", "0");
            x.sendResponseHeaders(fail ? 503 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return server;
    }

    @Test
    void aResendIsCountedByRouteAndACustomizerSeesTheBuilder() throws Exception {
        var server = flaky(new AtomicInteger());
        try {
            List<String> mine = new ArrayList<>();
            new ApplicationContextRunner()
                    .withUserConfiguration(Application.class)
                    .withBean(OliviaDbClientCustomizer.class, () -> new OliviaDbClientCustomizer() {
                        @Override
                        public void customize(OliviaDbClient.Builder b) {
                            b.onRetry(e -> mine.add(e.pathTemplate()));
                        }
                    })
                    .withPropertyValues(
                            "oliviadb.client.url=http://127.0.0.1:"
                                    + server.getAddress().getPort(),
                            "oliviadb.client.api-key=fixture",
                            "management.endpoints.jmx.exposure.include=health")
                    .run(app -> {
                        app.getBean(OliviaDbClient.class).request("GET", "/v1/aggregates/Customer/C1", null);
                        assertThat(mine).containsExactly("/v1/aggregates/Customer/{key}");
                        assertThat(app.getBean(MeterRegistry.class)
                                        .counter(
                                                "oliviadb.client.retries",
                                                "route",
                                                "/v1/aggregates/Customer/{key}",
                                                "method",
                                                "GET")
                                        .count())
                                .isEqualTo(1.0);
                    });
        } finally {
            server.stop(0);
        }
    }
}
