// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

/**
 * A key without the read scope: {@code /readyz} answers, the data catalog is refused with 403 (OpenAPI,
 * "ready" and "data_catalog"). That is not a broken client (OliviaDB/oliviadb#1155).
 */
class WriteOnlyKeyTest {
    private HttpServer server;
    private OliviaDbClient http;
    private volatile int catalog = 403;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean ready = exchange.getRequestURI().getPath().equals("/readyz");
            byte[] body = (ready ? "{}" : "{\"status\":" + catalog + ",\"detail\":\"needs the read scope\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", ready ? "application/json" : "application/problem+json");
            exchange.sendResponseHeaders(ready ? 200 : catalog, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        http = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("w".repeat(48))
                .build();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private Health health() {
        return new OliviaDbClientHealthIndicator(http, null).health();
    }

    @Test
    void aRefusedCatalogIsNotCheckedAndAnInvalidKeyIsDown() {
        Health h = health();
        assertEquals(Status.UP, h.getStatus(), h.getDetails().toString());
        assertEquals("not checked: the key has no read scope", h.getDetails().get("catalog"));
        catalog = 401;
        assertEquals(Status.DOWN, health().getStatus());
    }

    @Test
    void theSchemaCheckNamesTheScope() {
        var log = LogFactory.getLog(SchemaCheck.class);
        var failed = assertThrows(
                IllegalStateException.class,
                () -> SchemaCheck.run(SchemaCheck.Mode.FAIL, SchemaCheckTest.Generated.class, http, log));
        assertTrue(failed.getMessage().contains("give the key the read scope"), failed.getMessage());
        SchemaCheck.run(SchemaCheck.Mode.WARN, SchemaCheckTest.Generated.class, http, log);
    }
}
