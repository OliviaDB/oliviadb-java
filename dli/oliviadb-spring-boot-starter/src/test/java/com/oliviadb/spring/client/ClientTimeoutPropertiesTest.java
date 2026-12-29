// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

/** {@code oliviadb.client.retry-for} and {@code timeout} reach both clients; unset, each keeps its default. */
class ClientTimeoutPropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
            .withPropertyValues(
                    "oliviadb.client.url=http://127.0.0.1:1",
                    "oliviadb.client.native-address=127.0.0.1:1",
                    "oliviadb.client.connect-on-start=false",
                    "oliviadb.client.api-key=fixture");

    @Test
    void thePropertiesReachTheHttpClientAndTheNativePool() {
        runner.withPropertyValues("oliviadb.client.retry-for=4s", "oliviadb.client.timeout=750ms")
                .run(app -> {
                    var client = app.getBean(OliviaDbClient.class);
                    var pool = app.getBean(NativePool.class);
                    assertThat(ReflectionTestUtils.getField(client, "retryFor")).isEqualTo(Duration.ofSeconds(4));
                    assertThat(ReflectionTestUtils.getField(client, "timeout")).isEqualTo(Duration.ofMillis(750));
                    assertThat(ReflectionTestUtils.getField(pool, "retryForNanos"))
                            .isEqualTo(Duration.ofSeconds(4).toNanos());
                    assertThat(ReflectionTestUtils.getField(pool, "requestTimeout"))
                            .isEqualTo(Duration.ofMillis(750));
                });
    }

    @Test
    void unsetTheClientsKeepTheirDefaults() {
        var plain = OliviaDbClient.builder(URI.create("http://127.0.0.1:1"))
                .apiKey("fixture")
                .build();
        runner.run(app -> {
            var client = app.getBean(OliviaDbClient.class);
            var pool = app.getBean(NativePool.class);
            for (String field : new String[] {"retryFor", "timeout"}) {
                assertThat(ReflectionTestUtils.getField(client, field))
                        .isEqualTo(ReflectionTestUtils.getField(plain, field));
            }
            assertThat(ReflectionTestUtils.getField(pool, "retryForNanos"))
                    .isEqualTo(Duration.ofSeconds(15).toNanos());
            assertThat(ReflectionTestUtils.getField(pool, "requestTimeout")).isNull();
        });
    }

    @Test
    void theMetadataForEditorsNamesEveryProperty() throws Exception {
        String metadata;
        try (InputStream in = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            metadata = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (var method : OliviaDbClientProperties.class.getMethods()) {
            String name = method.getName();
            if (name.startsWith("set") && method.getParameterCount() == 1) {
                String property = name.substring(3)
                        .replaceAll("([a-z0-9])([A-Z])", "$1-$2")
                        .toLowerCase(java.util.Locale.ROOT);
                assertThat(metadata).contains("\"oliviadb.client." + property + "\"");
            }
        }
    }
}
