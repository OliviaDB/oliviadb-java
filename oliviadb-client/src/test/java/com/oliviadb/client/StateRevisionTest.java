// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * OliviaDB/oliviadb#257: the state document's counter is its {@code revision}. {@code statePut}
 * sends {@code expected_revision} (the deprecated {@code expected_version} of a map is renamed) and
 * reads {@code revision} from the answer.
 */
class StateRevisionTest {
    @Test
    void expectedRevisionIsSentAndTheRevisionIsRead() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            body.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = "{\"revision\":7,\"version\":7}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        try {
            OliviaDbClient c = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                    .apiKey("k")
                    .build();
            assertEquals(7, c.statePut(List.of("n"), "k", 1, null, 3L));
            assertTrue(body.get().contains("\"expected_revision\":3"), body.get());
            assertFalse(body.get().contains("expected_version"), body.get());
            assertEquals(
                    7, c.statePut(Map.of("namespace", List.of("n"), "key", "k", "value", 1, "expected_version", 0)));
            assertTrue(body.get().contains("\"expected_revision\":0"), body.get());
            assertFalse(body.get().contains("expected_version"), body.get());
        } finally {
            s.stop(0);
        }
    }

    /** docs/network-api.md: both members of the 409 are decimal strings. */
    @Test
    void aConflictOffersTheRevisionsAsLongs() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            byte[] b = "{\"status\":409,\"expected_revision\":\"1\",\"actual_revision\":\"7\"}"
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/problem+json");
            x.sendResponseHeaders(409, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        try {
            OliviaDbClient c = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                    .apiKey("k")
                    .build();
            OliviaDbException.ConflictException e = assertThrows(
                    OliviaDbException.ConflictException.class, () -> c.statePut(List.of("n"), "k", 1, null, 1L));
            assertEquals(OptionalLong.of(1), e.expectedRevision());
            assertEquals(OptionalLong.of(7), e.actualRevision());
        } finally {
            s.stop(0);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void theRevisionsOfAConflictCompareWithStateGet() throws Exception {
        OliviaDbClient c = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        List<String> ns = List.of("rev984", UUID.randomUUID().toString());
        c.statePut(ns, "k", 1, null, null);
        c.statePut(ns, "k", 2, null, null);
        OliviaDbException.ConflictException e =
                assertThrows(OliviaDbException.ConflictException.class, () -> c.statePut(ns, "k", 3, null, 1L));
        assertEquals(OptionalLong.of(1), e.expectedRevision());
        assertEquals(
                c.stateGet(ns, "k").path("revision").asLong(),
                e.actualRevision().orElseThrow());
    }

    @Test
    void bothNamesAreRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> OliviaDbClient.renamedExpectedRevision(Map.of("expected_version", 1, "expected_revision", 1)));
    }
}
