// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for #119 Java testing helpers: {@link OliviaDbFixtures} NDJSON fixture loading,
 * {@link OliviaDbContainer#defaultKey()}, and {@link TestJwtIssuer} fresh-tenant isolation
 * without server restart.
 */
class OliviaDbFixturesTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void defaultKeyPicksFirstOrNamedDefaultPrincipal() {
        try (OliviaDbContainer db = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.5.0")
                .withKey("first", Map.of())
                .withKey("second", Map.of("branch", "B1"))) {
            assertEquals("first", db.defaultPrincipal());
            assertEquals(db.key("first"), db.defaultKey());
            db.withDefaultPrincipal("second");
            assertEquals("second", db.defaultPrincipal());
            assertEquals(db.key("second"), db.defaultKey());
        }
        try (OliviaDbContainer empty = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.5.0")) {
            assertThrows(IllegalStateException.class, empty::defaultKey);
        }
    }

    @Test
    void jwtIssuerProducesValidEs256TokenMatchingPublicJwks() throws Exception {
        TestJwtIssuer issuer = new TestJwtIssuer();
        JsonNode jwks = JSON.readTree(issuer.jwksJson());
        JsonNode key = jwks.path("keys").get(0);
        assertEquals("EC", key.path("kty").asText());
        assertEquals("P-256", key.path("crv").asText());
        assertEquals("ES256", key.path("alg").asText());

        byte[] x = Base64.getUrlDecoder().decode(key.path("x").asText());
        byte[] y = Base64.getUrlDecoder().decode(key.path("y").asText());
        assertEquals(32, x.length);
        assertEquals(32, y.length);

        String token = issuer.mint("tenant-42", "sdk-agent", Map.of("branch", "B1"), List.of("read", "memory"));
        String[] parts = token.split("\\.");
        assertEquals(3, parts.length);

        JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertEquals("tenant-42", claims.path(TestJwtIssuer.TENANT_CLAIM).asText());
        assertEquals("sdk-agent", claims.path("sub").asText());
        assertEquals("oliviadb.read oliviadb.memory", claims.path("scope").asText());
        assertEquals("B1", claims.path("branch").asText());

        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec = params.getParameterSpec(ECParameterSpec.class);
        PublicKey pub = KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(new ECPoint(new BigInteger(1, x), new BigInteger(1, y)), spec));
        Signature verify = Signature.getInstance("SHA256withECDSAinP1363Format");
        verify.initVerify(pub);
        verify.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
        assertTrue(verify.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    void fixtureValidationRejectsBadSyntaxAndNonObjects() {
        try (OliviaDbClient dummy = OliviaDbClient.builder(URI.create("http://127.0.0.1:9"))
                .apiKey("fixture")
                .retries(0)
                .build()) {
            assertEquals(0, OliviaDbFixtures.loadNdjson(dummy, "\n# comment\n   \n"));

            var badJson = assertThrows(
                    IllegalArgumentException.class, () -> OliviaDbFixtures.loadNdjson(dummy, "# head\n\n{not-json}\n"));
            assertTrue(badJson.getMessage().contains("fixture line 3"), badJson.getMessage());

            var notObj = assertThrows(
                    IllegalArgumentException.class, () -> OliviaDbFixtures.loadNdjson(dummy, "# head\n[1, 2]\n"));
            assertTrue(notObj.getMessage().contains("fixture line 2"), notObj.getMessage());

            assertThrows(IllegalArgumentException.class, () -> OliviaDbFixtures.loadNdjson(dummy, "", 0));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void loadsNdjsonFixtureAndReportsRefusedBatchAgainstLiveServer(@TempDir Path tempDir) throws Exception {
        String pfx = "fx" + UUID.randomUUID().toString().substring(0, 6);
        String ndjson = "# seed shelves\n\n"
                + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx + "1\",\"fields\":{\"label\":\"one\",\"count\":1}}\n"
                + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx + "2\",\"fields\":{\"label\":\"two\",\"count\":2}}\n"
                + "# second batch\n"
                + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx + "3\",\"fields\":{\"label\":\"three\",\"count\":3}}\n"
                + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx + "4\",\"fields\":{\"label\":\"four\",\"count\":4}}\n"
                + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx + "5\",\"fields\":{\"label\":\"five\",\"count\":5}}\n";
        Path file = tempDir.resolve("shelves.ndjson");
        Files.writeString(file, ndjson, StandardCharsets.UTF_8);

        try (OliviaDbClient client = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .caFile(Path.of(System.getenv("OLIVIADB_CA_FILE")))
                .build()) {
            try {
                // Batch size 2 sends 3 transactions (2 + 2 + 1), all within sdk.olv's max 4 records.
                int applied = OliviaDbFixtures.loadNdjson(client, file, 2);
                assertEquals(5, applied);

                JsonNode got = client.request("GET", "/v1/aggregates/Shelf/" + pfx + "5", null);
                assertEquals("five", got.path("fields").path("label").asText());
                assertEquals(5, got.path("fields").path("count").asInt());

                // A batch with a failing op applies none of that batch and names its first line.
                String failing = "# header\n"
                        + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx
                        + "6\",\"fields\":{\"label\":\"six\",\"count\":6}}\n"
                        + "{\"op\":\"insert\",\"path\":\"Shelf/" + pfx
                        + "7\",\"fields\":{\"label\":\"bad\",\"count\":\"not-int\"}}\n";
                IllegalStateException err = assertThrows(
                        IllegalStateException.class, () -> OliviaDbFixtures.loadNdjson(client, failing, 2));
                assertTrue(err.getMessage().contains("fixture lines from 2"), err.getMessage());
                assertTrue(err.getCause() instanceof OliviaDbException);
                // Op on line 2 was rolled back with the refused batch.
                OliviaDbException notFound = assertThrows(
                        OliviaDbException.class,
                        () -> client.request("GET", "/v1/aggregates/Shelf/" + pfx + "6", null));
                assertEquals(404, notFound.status());
            } finally {
                for (int i = 1; i <= 5; i++) {
                    try {
                        client.request("DELETE", "/v1/aggregates/Shelf/" + pfx + i, null);
                    } catch (OliviaDbException ignored) {
                        // already deleted or absent
                    }
                }
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_BIN", matches = ".+")
    void freshTenantJwtIsolatesTenantsWithoutRestartOnLiveServer(@TempDir Path dir) throws Exception {
        TestJwtIssuer issuer = new TestJwtIssuer();
        Path schema = Path.of("src/test/resources/sdk.olv").toAbsolutePath().normalize();
        Files.copy(schema, dir.resolve("sdk.olv"));
        Files.writeString(dir.resolve("jwks.json"), issuer.jwksJson(), StandardCharsets.UTF_8);

        // Self-signed TLS certificate for the temporary test server.
        Process openssl = new ProcessBuilder(
                        "openssl",
                        "req",
                        "-x509",
                        "-newkey",
                        "ec",
                        "-pkeyopt",
                        "ec_paramgen_curve:P-256",
                        "-nodes",
                        "-days",
                        "2",
                        "-subj",
                        "/CN=localhost",
                        "-addext",
                        "subjectAltName=DNS:localhost,IP:127.0.0.1",
                        "-addext",
                        "basicConstraints=critical,CA:FALSE",
                        "-keyout",
                        dir.resolve("server.key").toString(),
                        "-out",
                        dir.resolve("server.pem").toString())
                .redirectErrorStream(true)
                .start();
        assertEquals(0, openssl.waitFor());

        int httpPort = freePort();
        int nativePort = freePort();
        String cfg = "{\"listen\":\"127.0.0.1:" + httpPort + "\",\"native_listen\":\"127.0.0.1:" + nativePort
                + "\",\"dir\":\"data\",\"schema\":\"sdk.olv\","
                + "\"tls\":{\"cert\":\"server.pem\",\"key\":\"server.key\"},"
                + "\"jwt\":{\"issuer\":\"" + TestJwtIssuer.ISSUER + "\",\"audience\":\"" + TestJwtIssuer.AUDIENCE
                + "\",\"jwks_file\":\"jwks.json\",\"tenant_claim\":\"" + TestJwtIssuer.TENANT_CLAIM + "\"}}";
        Files.writeString(dir.resolve("config.json"), cfg, StandardCharsets.UTF_8);

        Process server = new ProcessBuilder(System.getenv("OLIVIADB_SERVER_BIN"), "--config", "config.json")
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve("server.log").toFile())
                .start();
        try {
            URI baseUri = URI.create("https://localhost:" + httpPort);
            Path ca = dir.resolve("server.pem");
            String tokenA = issuer.mint("tenant-a", "sdk-agent", Map.of(), List.of("read", "memory"));
            String tokenB = issuer.mint("tenant-b", "sdk-agent", Map.of(), List.of("read", "memory"));
            assertNotEquals(tokenA, tokenB);

            waitUntilReady(baseUri, ca, tokenA);

            try (OliviaDbClient httpA = OliviaDbClient.builder(baseUri)
                            .token(tokenA)
                            .caFile(ca)
                            .build();
                    OliviaDbClient httpB = OliviaDbClient.builder(baseUri)
                            .token(tokenB)
                            .caFile(ca)
                            .build();
                    NativeClient natA = NativeClient.connectTls(
                            "localhost", nativePort, new NativeClient.TlsOptions().caFile(ca), "bearer", tokenA);
                    NativeClient natB = NativeClient.connectTls(
                            "localhost", nativePort, new NativeClient.TlsOptions().caFile(ca), "bearer", tokenB)) {
                int loaded = OliviaDbFixtures.loadNdjson(
                        httpA,
                        "{\"op\":\"insert\",\"path\":\"Shelf/onlyA\",\"fields\":{\"label\":\"from-a\",\"count\":42}}\n");
                assertEquals(1, loaded);

                JsonNode aHttp = httpA.request("GET", "/v1/aggregates/Shelf/onlyA", null);
                assertEquals("from-a", aHttp.path("fields").path("label").asText());
                assertEquals(
                        "from-a",
                        natA.get("/Shelf/onlyA", Map.of())
                                .toJson(false)
                                .path("fields")
                                .path("label")
                                .asText());

                OliviaDbException bHttpErr = assertThrows(
                        OliviaDbException.class, () -> httpB.request("GET", "/v1/aggregates/Shelf/onlyA", null));
                assertEquals(404, bHttpErr.status());
                OliviaDbException bNatErr =
                        assertThrows(OliviaDbException.class, () -> natB.get("/Shelf/onlyA", Map.of()));
                assertEquals(404, bNatErr.status());
            }
        } finally {
            server.destroy();
            if (!server.waitFor(5, TimeUnit.SECONDS)) {
                server.destroyForcibly();
                server.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static void waitUntilReady(URI baseUri, Path ca, String token) throws InterruptedException {
        try (OliviaDbClient probe = OliviaDbClient.builder(baseUri)
                .token(token)
                .caFile(ca)
                .retries(0)
                .build()) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                try {
                    probe.request("GET", "/readyz", null);
                    return;
                } catch (RuntimeException ignored) {
                    Thread.sleep(50);
                }
            }
            throw new IllegalStateException("test server did not become ready at " + baseUri);
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }
}
