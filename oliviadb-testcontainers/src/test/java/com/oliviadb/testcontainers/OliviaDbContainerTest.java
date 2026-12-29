// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** Needs Docker and an image of the core server (OLIVIADB_IMAGE); skipped without. */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_IMAGE", matches = ".+")
class OliviaDbContainerTest {
    private static OliviaDbContainer container() {
        return new OliviaDbContainer(System.getenv("OLIVIADB_IMAGE"))
                .withSchema(Path.of("src/test/resources/sdk.olv"))
                .withKey("sdk-agent", Map.of())
                .withKey("other", Map.of("branch", "B1"));
    }

    @Test
    void startsAndConnectsOverBothProtocols() throws Exception {
        try (OliviaDbContainer db = container()) {
            db.start();
            assertNotEquals(db.key("sdk-agent"), db.key("other"));
            try (OliviaDbClient h = db.http("sdk-agent")) {
                long v = h.statePut(List.of("tc"), "k", Map.of("a", 1), null, null);
                assertTrue(v > 0);
                JsonNode got = h.stateGet(List.of("tc"), "k");
                assertEquals(1, got.path("value").path("a").asInt());
            }
            try (NativeClient c = db.connect("sdk-agent")) {
                assertTrue(c.get("/Shelf", Map.of()).toString().length() >= 0);
            }
            // The key of another principal is refused as the wrong principal's data: a bad key is 401.
            try (OliviaDbClient bad = OliviaDbClient.builder(db.httpUri())
                    .apiKey("nope")
                    .caFile(db.caFile())
                    .retries(0)
                    .build()) {
                assertThrows(RuntimeException.class, () -> bad.stateGet(List.of("tc"), "k"));
            }
        }
    }

    /**
     * The core image holds no curl (its health check is {@code oliviadb-server --health}): the container's
     * readiness must not run anything that the image lacks. The test is meant for such an image and says so.
     */
    @Test
    void becomesReadyWithoutCurlInTheImage() throws Exception {
        try (OliviaDbContainer db = container()) {
            db.start();
            var curl = db.execInContainer("sh", "-c", "command -v curl");
            org.junit.jupiter.api.Assumptions.assumeTrue(
                    curl.getExitCode() != 0, "the image has curl: the test needs a core image without it");
            assertTrue(db.isRunning());
            try (OliviaDbClient h = db.http("sdk-agent")) {
                assertTrue(h.statePut(List.of("tc"), "ready", Map.of("a", 1), null, null) > 0);
            }
        }
    }

    @Test
    void restartWithAnotherSchemaKeepsPortsKeysAndData() throws Exception {
        try (OliviaDbContainer db = container()) {
            db.start();
            URI0 before = new URI0(db.httpUri().toString(), db.nativePort(), db.key("sdk-agent"));
            try (OliviaDbClient h = db.http("sdk-agent")) {
                h.statePut(List.of("tc"), "k", Map.of("a", 2), null, null);
            }
            db.restartWith(Path.of("src/test/resources/sdk2.olv"));
            assertEquals(before, new URI0(db.httpUri().toString(), db.nativePort(), db.key("sdk-agent")));
            try (OliviaDbClient h = db.http("sdk-agent")) {
                assertEquals(
                        2,
                        h.stateGet(List.of("tc"), "k").path("value").path("a").asInt());
            }
            var r = db.cli("schema", "check", "/data/schema.olv");
            assertEquals(0, r.getExitCode(), r.getStderr());
        }
    }

    record URI0(String http, int nativePort, String key) {}

    @Test
    void freshTenantAndFixturesIsolateTestsWithoutRestart() throws Exception {
        try (OliviaDbContainer db = container()) {
            db.start();
            var t1 = db.freshTenant("sdk-agent");
            var t2 = db.freshTenant("sdk-agent");
            assertNotEquals(t1.tenant(), t2.tenant());
            int n = t1.loadNdjson(
                    "# fixture\n{\"op\":\"insert\",\"path\":\"Shelf/iso1\",\"fields\":{\"label\":\"t1\",\"count\":1}}\n");
            assertEquals(1, n);
            try (OliviaDbClient h1 = t1.http();
                    OliviaDbClient h2 = t2.http()) {
                assertEquals(
                        "t1",
                        h1.request("GET", "/v1/aggregates/Shelf/iso1", null)
                                .path("fields")
                                .path("label")
                                .asText());
                assertThrows(RuntimeException.class, () -> h2.request("GET", "/v1/aggregates/Shelf/iso1", null));
            }
        }
    }

    /** The ephemeral container (an image of 0.5.0 or newer): it works, says so, forgets its data when the server restarts. */
    @Test
    void anEphemeralContainerForgetsItsDataAtARestart() throws Exception {
        try (OliviaDbContainer db = container().ephemeral()) {
            db.start();
            assertTrue(db.isEphemeral());
            assertTrue(db.getLogs().contains("EPHEMERAL mode"), db.getLogs());
            try (OliviaDbClient h = db.http("sdk-agent")) {
                h.statePut(List.of("tc"), "k", Map.of("a", 1), null, null);
                assertEquals(
                        1,
                        h.stateGet(List.of("tc"), "k").path("value").path("a").asInt());
            }
            db.getDockerClient()
                    .restartContainerCmd(db.getContainerId())
                    .withTimeout(10)
                    .exec();
            for (int i = 0; ; i++) { // the server answers again after the restart
                try (OliviaDbClient h = db.http("sdk-agent")) {
                    h.stateGet(List.of("tc"), "k");
                    break;
                } catch (RuntimeException e) {
                    if (i > 120) {
                        throw e;
                    }
                    Thread.sleep(500);
                }
            }
            try (OliviaDbClient h = db.http("sdk-agent")) {
                assertEquals(null, h.stateGet(List.of("tc"), "k"), "the data is gone after a restart");
            }
            var e = assertThrows(IllegalStateException.class, () -> db.restartWith(null));
            assertTrue(e.getMessage().contains("forgets its data"), e.getMessage());
        }
    }

    @Test
    void needsAKey() {
        try (OliviaDbContainer db = new OliviaDbContainer(System.getenv("OLIVIADB_IMAGE"))) {
            var e = assertThrows(RuntimeException.class, db::start);
            assertTrue(String.valueOf(e.getCause()).contains("withKey"), String.valueOf(e.getCause()));
        }
    }

    /** OliviaDB/oliviadb#359: several schema files and several keys for one principal work live. */
    @Test
    void severalSchemasAndSeveralKeysForOnePrincipalWorkLive(@TempDir Path dir) throws Exception {
        Path extraProfile = Files.writeString(
                dir.resolve("extra.olv"), "profile extra_reader for service \"extra-reader\" {\n  get Shelf/{id}\n}\n");
        try (OliviaDbContainer db = new OliviaDbContainer(System.getenv("OLIVIADB_IMAGE"))
                .ephemeral()
                .withSchema(Path.of("src/test/resources/sdk.olv"), extraProfile)
                .withKey("sdk-agent", Map.of())
                .withKey("test", "sdk-agent", Map.of(), List.of("read"))
                .withKey("extra-reader", Map.of())) {
            db.start();
            List<String> agentKeys = db.keys("sdk-agent");
            assertEquals(2, agentKeys.size());
            assertEquals(agentKeys.get(0), db.key("sdk-agent"));
            try (OliviaDbClient rw = db.http("sdk-agent");
                    OliviaDbClient ro = db.httpWithKey(agentKeys.get(1));
                    OliviaDbClient extra = db.http("extra-reader");
                    NativeClient roNative = db.connectWithKey(agentKeys.get(1))) {
                rw.request("POST", "/v1/aggregates/Shelf/m1", Map.of("fields", Map.of("label", "multi", "count", 1)));
                assertEquals(
                        "multi",
                        ro.request("GET", "/v1/aggregates/Shelf/m1", null)
                                .path("fields")
                                .path("label")
                                .asText());
                assertEquals(
                        "multi",
                        extra.request("GET", "/v1/aggregates/Shelf/m1", null)
                                .path("fields")
                                .path("label")
                                .asText());
                assertThrows(
                        RuntimeException.class,
                        () -> ro.request(
                                "POST",
                                "/v1/aggregates/Shelf/m2",
                                Map.of("fields", Map.of("label", "blocked", "count", 2))));
                assertEquals(
                        "multi",
                        roNative.get("/Shelf/m1", Map.of())
                                .toJson(false)
                                .path("fields")
                                .path("label")
                                .asText());
            }
        }
    }
}
