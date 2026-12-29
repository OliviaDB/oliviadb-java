// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import com.oliviadb.spring.client.OliviaDbClientHealthIndicator;
import com.oliviadb.spring.client.OliviaDbConnectionDetails;
import com.oliviadb.spring.client.OliviaDbOAuth2AutoConfiguration;
import com.oliviadb.spring.client.OliviaDbTokenSupplier;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

/**
 * The starter goes on after its first token expired, and its health stays up (OliviaDB/oliviadb#1153): a token bean, a
 * connection-details bean and Spring Security's OAuth2 client, against a server with the test's own issuer.
 */
class TokenRenewalTest {
    @TempDir
    static Path dir;

    private static Issuer issuer;
    private static Process server;
    private static String url;
    private static String nativeAddress;
    private static Path ca;

    @BeforeAll
    static void start() throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set: no server to start");
        issuer = new Issuer(dir);
        Files.writeString(dir.resolve("schema.olv"), """
                schema tok version 1
                aggregate Box {
                  key id: string(20)
                  1 name: string(80)
                }
                profile app for service "app" {
                  consistency strong
                  get  Box/{id}
                  list Box limit 100
                }
                """);
        String certificates = System.getenv("OLIVIADB_TEST_DIR");
        boolean tls = certificates != null && Files.exists(Path.of(certificates, "server.pem"));
        int port = freePort();
        String nativeConfig = "";
        if (tls) {
            ca = dir.resolve("server.pem");
            Files.copy(Path.of(certificates, "server.pem"), ca);
            Files.copy(Path.of(certificates, "server.key"), dir.resolve("server.key"));
            int nativePort = freePort();
            nativeAddress = "localhost:" + nativePort;
            nativeConfig = "\"native_listen\": \"127.0.0.1:" + nativePort + "\", \"tls\": {\"cert\": \"server.pem\","
                    + " \"key\": \"server.key\"},";
        }
        Files.writeString(dir.resolve("config.json"), """
                {"listen": "127.0.0.1:%d", "dir": "data", "schema": "schema.olv", %s %s "api_keys": []}
                """.formatted(port, nativeConfig, issuer.config()));
        server = new ProcessBuilder(binary, "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        url = (tls ? "https://localhost:" : "http://127.0.0.1:") + port;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (true) {
            var builder = OliviaDbClient.builder(URI.create(url)).token("none");
            if (tls) {
                builder.caFile(ca);
            }
            try (var client = builder.build()) {
                client.request("GET", "/readyz", null);
                return;
            } catch (OliviaDbException notYet) {
                if (!server.isAlive() || System.nanoTime() > end) {
                    throw new IllegalStateException("no server:\n" + Files.readString(dir.resolve("server.log")));
                }
                server.waitFor(20, TimeUnit.MILLISECONDS);
            }
        }
    }

    @AfterAll
    static void stop() throws InterruptedException {
        if (server != null) {
            server.destroy();
            server.waitFor(20, TimeUnit.SECONDS);
        }
    }

    private static int freePort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static ApplicationContextRunner runner() {
        var runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        OliviaDbOAuth2AutoConfiguration.class, OliviaDbClientAutoConfiguration.class))
                .withPropertyValues("oliviadb.client.url=" + url);
        return ca == null ? runner : runner.withPropertyValues("oliviadb.client.ca-file=" + ca);
    }

    /** Waits until the server refuses {@code token}. */
    private static void ended(String token) throws Exception {
        var builder = OliviaDbClient.builder(URI.create(url)).token(token);
        if (ca != null) {
            builder.caFile(ca);
        }
        try (var client = builder.build()) {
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

    /** The application's client and health, before and after its first token ends. */
    private static void goesOn(
            org.springframework.context.ApplicationContext context, java.util.function.Supplier<String> first)
            throws Exception {
        OliviaDbClient client = context.getBean(OliviaDbClient.class);
        client.request("GET", "/v1/aggregates/Box", null);
        ended(first.get());
        var health = context.getBean(OliviaDbClientHealthIndicator.class).health();
        assertEquals(Status.UP, health.getStatus(), health.toString());
        client.request("GET", "/v1/aggregates/Box", null);
    }

    @Test
    void theApplicationsTokenBeanIsAskedAgainOverHttpAndNative() {
        var tokens = issuer.new Tokens(Issuer.ENDING);
        var runner = runner().withBean(OliviaDbTokenSupplier.class, () -> tokens::get);
        if (nativeAddress != null) {
            runner = runner.withPropertyValues("oliviadb.client.native-address=" + nativeAddress);
        }
        runner.run(context -> {
            NativePool pool = nativeAddress == null ? null : context.getBean(NativePool.class);
            goesOn(context, () -> tokens.given.get(0));
            if (pool != null) {
                pool.get("Box", Map.of());
            }
        });
    }

    @Test
    void theApplicationsConnectionDetailsAreAskedAgain() {
        var tokens = issuer.new Tokens(3600, Issuer.ENDING);
        runner().withBean(OliviaDbConnectionDetails.class, () -> new OliviaDbConnectionDetails() {
                    @Override
                    public String getUrl() {
                        return url;
                    }

                    @Override
                    public String getToken() {
                        return tokens.get();
                    }

                    @Override
                    public Path getCaFile() {
                        return ca;
                    }
                })
                // The first call of getToken() only tells the starter that there is a token.
                .run(context -> goesOn(context, () -> tokens.given.get(1)));
    }

    @Test
    void springSecuritysOAuth2ClientGivesTheToken() throws Exception {
        var tokens = issuer.new Tokens(Issuer.ENDING);
        HttpServer idp = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        idp.createContext("/token", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("{\"access_token\": \"" + tokens.get() + "\", \"token_type\": \"Bearer\","
                            + " \"expires_in\": 300}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        idp.start();
        try {
            var registration = ClientRegistration.withRegistrationId("oliviadb")
                    .clientId("app")
                    .clientSecret("secret-of-the-test")
                    .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                    .tokenUri("http://127.0.0.1:" + idp.getAddress().getPort() + "/token")
                    .build();
            runner().withPropertyValues("oliviadb.client.oauth2-registration-id=oliviadb")
                    .withBean(
                            ClientRegistrationRepository.class,
                            () -> new InMemoryClientRegistrationRepository(registration))
                    .run(context -> {
                        goesOn(context, () -> tokens.given.get(0));
                        assertEquals(2, tokens.given.size());
                    });
        } finally {
            idp.stop(0);
        }
    }
}
