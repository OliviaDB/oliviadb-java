// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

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

    @Test
    void bothNamesAreRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> OliviaDbClient.renamedExpectedRevision(Map.of("expected_version", 1, "expected_revision", 1)));
    }
}
