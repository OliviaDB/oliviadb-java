// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;

/** {@code oliviadb.client.url} with several nodes (OliviaDB/oliviadb#1164): the first one here is not there. */
class SeveralNodesTest {
    private static HttpServer node;
    private static String dead;
    private static String live;

    @BeforeAll
    static void start() throws IOException {
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            dead = "http://127.0.0.1:" + s.getLocalPort();
        }
        node = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        node.createContext("/", exchange -> {
            byte[] body = "{\"node\": \"live\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        node.start();
        live = "http://127.0.0.1:" + node.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        node.stop(0);
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
                .withPropertyValues("oliviadb.client.api-key=k", "oliviadb.client.schema-check=off");
    }

    private static void reaches(ApplicationContextRunner runner) {
        runner.run(context -> assertEquals(
                "live",
                context.getBean(OliviaDbClient.class)
                        .request("GET", "/readyz", null)
                        .path("node")
                        .asText()));
    }

    @Test
    void commaSeparated() {
        reaches(runner().withPropertyValues("oliviadb.client.url=" + dead + ", " + live));
    }

    /** As a YAML list arrives: indexed names. */
    @Test
    void aList() {
        reaches(runner().withInitializer(context -> context.getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "yaml", Map.of("oliviadb.client.url[0]", dead, "oliviadb.client.url[1]", live)))));
    }
}
