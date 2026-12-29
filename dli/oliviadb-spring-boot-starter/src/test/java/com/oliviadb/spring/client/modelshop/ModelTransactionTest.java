// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.modelshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.schema.SchemaEmitter;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/** {@code @Transactional} over the model, against a server started from {@code OLIVIADB_SERVER_BIN}. */
class ModelTransactionTest {
    @TempDir
    static Path dir;

    private static Process server;
    private static ConfigurableApplicationContext context;
    private static Shop shop;
    private static Customers customers;
    private static EntityDb db;

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan
    static class App {}

    @BeforeAll
    static void start() throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set: no server to start");
        Files.writeString(dir.resolve("schema.olv"), SchemaEmitter.emit("shop", 1, Customer.class, Order.class) + """

                        profile app for service "app" {
                          consistency strong
                          idempotency keep 1d
                          get    Customer/{id}/**
                          insert Customer
                          insert Customer/{id}/Order
                          update Customer/{id}
                        }
                        """);
        int port;
        try (var s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        String hash = HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256").digest("shop-test-key".getBytes(StandardCharsets.UTF_8)));
        Files.writeString(dir.resolve("config.json"), """
                {"listen": "127.0.0.1:%d", "dir": "data", "schema": "schema.olv",
                 "api_keys": [{"sha256": "%s", "tenant": "shop", "principal": "app", "scopes": ["read", "write"]}]}
                """.formatted(port, hash));
        server = new ProcessBuilder(binary, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        String url = "http://127.0.0.1:" + port;
        HttpClient http = HttpClient.newHttpClient();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (true) {
            try {
                var ready = HttpRequest.newBuilder(URI.create(url + "/readyz")).build();
                if (http.send(ready, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    break;
                }
            } catch (IOException notYet) {
                // the server is not listening yet
            }
            if (!server.isAlive() || System.nanoTime() > end) {
                throw new IllegalStateException("no server:\n" + Files.readString(dir.resolve("server.log")));
            }
            server.waitFor(20, TimeUnit.MILLISECONDS);
        }
        var app = new SpringApplication(App.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        context = app.run(
                "--oliviadb.client.url=" + url,
                "--oliviadb.client.api-key=shop-test-key",
                "--oliviadb.client.schema-check=off",
                "--oliviadb.model.schema=shop",
                "--oliviadb.model.packages=com.oliviadb.spring.client.modelshop");
        shop = context.getBean(Shop.class);
        customers = context.getBean(Customers.class);
        db = context.getBean(EntityDb.class);
    }

    @AfterAll
    static void stop() throws InterruptedException {
        if (context != null) {
            context.close();
        }
        if (server != null) {
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
    }

    private static BigDecimal balance(String id) {
        return customers.get(db.ref(Customer.class, id)).balance;
    }

    @Test
    void theOrderTakesTheMoneyAndARefusalOrAnExceptionSendsNothing() {
        db.insert(new Customer("C1", "Ann", "10.00"));
        shop.place("C1", new Order("o-1", new BigDecimal("4.00")));
        assertEquals(new BigDecimal("6.00"), balance("C1"));
        assertThrows(Customer.NoMoney.class, () -> shop.place("C1", new Order("o-2", new BigDecimal("7.00"))));
        assertThrows(ArithmeticException.class, () -> shop.placeAndFail("C1", new Order("o-3", BigDecimal.ONE)));
        assertEquals(new BigDecimal("6.00"), balance("C1"));
    }

    @Test
    void aReadAndASaveInATransactionalMethodAreOneTransaction() {
        db.insert(new Customer("C2", "Bo", "1.00"));
        shop.rename("C2", "Bob");
        assertEquals("Bob", customers.get(db.ref(Customer.class, "C2")).name);
    }
}
