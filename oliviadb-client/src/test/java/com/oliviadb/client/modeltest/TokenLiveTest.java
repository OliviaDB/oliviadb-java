// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** A token given as a function (OliviaDB/oliviadb#1153) with tokens that expire, against a server. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TokenLiveTest {
    private static final String SCHEMA = """
            schema tok version 1
            aggregate Box {
              key id: string(20)
              1 name: string(80)
            }
            profile app for service "app" {
              consistency strong
              idempotency keep 1d
              get    Box/{id}
              list   Box limit 100
              insert Box
            }
            """;

    @TempDir
    static Path dir;

    private Issuer issuer;
    private ModelServer server;

    @BeforeAll
    void start() throws Exception {
        issuer = new Issuer(dir);
        server = ModelServer.start(dir, SCHEMA, issuer.config());
    }

    @AfterAll
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private OliviaDbClient.Builder http() {
        var b = OliviaDbClient.builder(URI.create(server.url));
        if (server.ca != null) {
            b.caFile(server.ca);
        }
        return b;
    }

    private NativePool pool(Supplier<String> tokens) {
        Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
        return NativePool.tls(
                List.of(server.nativeHost + ":" + server.nativePort),
                new NativeClient.TlsOptions().caFile(server.ca),
                "bearer",
                tokens,
                2);
    }

    /** Waits until the server refuses {@code token}. */
    private void ended(String token) throws InterruptedException {
        try (var client = http().token(token).build()) {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (true) {
                try {
                    client.request("GET", "/v1/aggregates/Box", null);
                } catch (OliviaDbException.AuthenticationException e) {
                    return;
                }
                assertTrue(System.nanoTime() < end, "the token did not end");
                TimeUnit.MILLISECONDS.sleep(100);
            }
        }
    }

    private static ObjectNode box(String id) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        body.putObject("fields").put("name", id);
        return body;
    }

    @Test
    void afterA401TheRequestGoesOnceMoreWithANewTokenAWriteToo() throws Exception {
        var tokens = issuer.new Tokens(Issuer.ENDING);
        try (var client = http().tokenSupplier(tokens).build()) {
            client.request("GET", "/v1/aggregates/Box", null);
            ended(tokens.given.get(0));
            client.request("POST", "/v1/aggregates/Box/http-write", box("http-write"));
            assertEquals(2, tokens.given.size());
            assertEquals(
                    "http-write",
                    client.request("GET", "/v1/aggregates/Box/http-write", null)
                            .path("fields")
                            .path("name")
                            .asText());
        }
    }

    @Test
    void theSameEndedTokenIsAnswered401Once() throws Exception {
        String token = issuer.token(Issuer.ENDING);
        ended(token);
        var asked = new java.util.concurrent.atomic.AtomicInteger();
        try (var client = http().tokenSupplier(() -> {
                    asked.incrementAndGet();
                    return token;
                })
                .build()) {
            var refused = assertThrows(
                    OliviaDbException.AuthenticationException.class,
                    () -> client.request("GET", "/v1/aggregates/Box", null));
            assertEquals(401, refused.status());
            assertEquals(2, asked.get());
        }
    }

    @Test
    void aTokenNearItsExpiryIsReplacedBeforeTheServerRefusesIt() throws Exception {
        var tokens = issuer.new Tokens(5);
        try (var client = http().tokenSupplier(tokens).build()) {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (tokens.given.size() < 2) {
                client.request("GET", "/v1/aggregates/Box", null);
                assertTrue(System.nanoTime() < end, "not asked again");
                TimeUnit.MILLISECONDS.sleep(100);
            }
        }
    }

    @Test
    void theNativePoolConnectsAgainAfterA401AWriteToo() throws Exception {
        var tokens = issuer.new Tokens(Issuer.ENDING);
        try (var pool = pool(tokens)) {
            pool.get("Box", Map.of());
            ended(tokens.given.get(0));
            pool.write("POST", "Box/native-write", box("native-write"));
            pool.write("POST", "Box/native-write-2", box("native-write-2"));
            assertEquals(2, tokens.given.size());
            for (String id : List.of("native-write", "native-write-2")) {
                var node = pool.get("Box/" + id, Map.of()).toJson(false);
                assertEquals(id, node.path("fields").path("name").asText(), node.toString());
            }
        }
    }

    @Test
    void theNativePoolMovesToANewTokenBeforeTheOldOneEnds() throws Exception {
        var tokens = issuer.new Tokens(5);
        try (var pool = pool(tokens)) {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (tokens.given.size() < 2) {
                pool.get("Box", Map.of());
                assertTrue(System.nanoTime() < end, "not asked again");
                TimeUnit.MILLISECONDS.sleep(100);
            }
            pool.get("Box", Map.of());
        }
    }
}
