// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.slicemodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.schema.SchemaEmitter;
import com.oliviadb.data.test.DataOliviaDbTest;
import com.oliviadb.spring.client.ModelTransactionManager;
import java.io.IOException;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@code @DataOliviaDbTest} with the model (OliviaDB/oliviadb#327): the {@code EntityDb}, its transaction manager and the
 * application's model repositories are the data layer; other components are not. Against a server started from
 * {@code OLIVIADB_SERVER_BIN}.
 */
@DataOliviaDbTest
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+", disabledReason = "no server to start")
class ModelSliceTest {
    @TempDir
    static Path dir;

    private static Process server;
    private static String url;

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @ComponentScan(
            basePackageClasses = ModelSliceTest.class,
            excludeFilters = @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class))
    static class App {}

    @DynamicPropertySource
    static void server(DynamicPropertyRegistry properties) throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Files.writeString(dir.resolve("schema.olv"), SchemaEmitter.emit("slice", 1, Item.class) + """

                        profile app for service "app" {
                          consistency strong
                          idempotency keep 1d
                          get    Item/{id}
                          insert Item
                        }
                        """);
        int port;
        try (var s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        String hash = HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest("slice-key".getBytes(StandardCharsets.UTF_8)));
        Files.writeString(dir.resolve("config.json"), """
                {"listen": "127.0.0.1:%d", "dir": "data", "schema": "schema.olv",
                 "api_keys": [{"sha256": "%s", "tenant": "shop", "principal": "app", "scopes": ["read", "write"]}]}
                """.formatted(port, hash));
        server = new ProcessBuilder(binary, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        url = "http://127.0.0.1:" + port;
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
        properties.add("oliviadb.client.url", () -> url);
        properties.add("oliviadb.client.api-key", () -> "slice-key");
        properties.add("oliviadb.client.schema-check", () -> "off");
        properties.add("oliviadb.model.schema", () -> "slice");
        properties.add("oliviadb.model.packages", () -> "com.oliviadb.data.slicemodel");
    }

    @AfterAll
    static void stop() throws InterruptedException {
        if (server != null) {
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
    }

    @Autowired
    ApplicationContext context;

    @Test
    void theModelIsPartOfTheSlice() {
        assertThat(context.getBeansOfType(ModelTransactionManager.class)).hasSize(1);
        Items items = context.getBean(Items.class);
        EntityDb db = context.getBean(EntityDb.class);
        db.insert(new Item("i1", "pen"));
        assertThat(items.get(db.ref(Item.class, "i1")).name()).isEqualTo("pen");
        assertThat(context.getBeansOfType(BusinessService.class)).isEmpty();
    }
}
