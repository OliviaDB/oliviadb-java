// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** OliviaDB/oliviadb#269: a fixture of several roots loads under {@code txn scope aggregate}. */
class OliviaDbFixturesMultiRootTest {
    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** A node that refuses (403) a transaction that writes more than one root, or any with {@code poison}. */
    private OliviaDbClient client(String poison) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // Writes only: the client also asks a node once for its capabilities, with no body.
            if (!body.isEmpty()) {
                bodies.add(body);
            }
            var roots = new HashSet<String>();
            var m = Pattern.compile("\"path\":\"(Customer/[^/\"]+)").matcher(body);
            while (m.find()) {
                roots.add(m.group(1));
            }
            boolean refuse = roots.size() > 1 || (poison != null && body.contains(poison));
            String answer = refuse
                    ? "{\"type\":\"forbidden\",\"title\":\"scope\",\"status\":403,\"retryable\":false}"
                    : "{\"version\":5,\"results\":[]}";
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(refuse ? 403 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .build();
    }

    private static String fixture(int roots) {
        StringBuilder b = new StringBuilder();
        for (int i = 1; i <= roots; i++) {
            b.append("{\"op\":\"insert\",\"path\":\"Customer/C").append(i).append("\",\"fields\":{}}\n");
            b.append("{\"op\":\"insert\",\"path\":\"Customer/C").append(i).append("/Note/1\",\"fields\":{}}\n");
        }
        return b.toString();
    }

    @Test
    void aBatchOfSeveralRootsRefusedWith403IsSentAgainPerRoot() throws Exception {
        OliviaDbClient c = client(null);
        // 3 roots with a note each = 6 operations in batches of 4: the first batch (C1, C2) is
        // refused whole, then sent per root; later batches are cut that way at once.
        assertEquals(6, OliviaDbFixtures.loadNdjson(c, fixture(3), 4));
        assertEquals(4, bodies.size(), bodies.toString());
    }

    @Test
    void aRefusalThatIsNotAboutRootsStillNamesItsFirstLine() throws Exception {
        OliviaDbClient c = client("Customer/C2/Note");
        IllegalStateException e =
                assertThrows(IllegalStateException.class, () -> OliviaDbFixtures.loadNdjson(c, fixture(3), 4));
        assertEquals(true, e.getMessage().startsWith("fixture lines from 3: 403"), e.getMessage());
    }
}
