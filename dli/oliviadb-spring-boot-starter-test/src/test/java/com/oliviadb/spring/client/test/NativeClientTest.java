// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link ClientTests} over the native protocol (TLS), HTTP for the health check. */
@SpringBootTest(classes = ClientApp.class)
@EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
class NativeClientTest extends ClientTests {
    @DynamicPropertySource
    static void server(DynamicPropertyRegistry r) {
        r.add("oliviadb.client.native-address", () -> System.getenv("OLIVIADB_NATIVE_ADDR"));
        r.add("oliviadb.client.url", () -> System.getenv("OLIVIADB_SERVER_URL"));
        r.add("oliviadb.client.api-key", () -> System.getenv("OLIVIADB_API_KEY"));
        r.add("oliviadb.client.ca-file", () -> System.getenv("OLIVIADB_CA_FILE"));
        r.add("oliviadb.client.db-class", () -> "com.oliviadb.gen.sdk.sdk.SdkDb");
    }
}
