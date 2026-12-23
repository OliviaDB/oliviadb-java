// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

/**
 * A node that does not serve (a standby, or one shutting down) is left together with its connection:
 * behind one address for both nodes of a high-availability pair (a Kubernetes Service, a TCP load
 * balancer) the node is picked per connection, so a request sent again on the kept connection reaches
 * the same node for ever. The 503 is the one of the HA listener (core {@code docs/ha.md}).
 */
class StandbyReconnectTest {
    /** The status of each request, with the connection (the client's port) numbered as it first came. */
    private static List<String> run(String kind, String method, boolean fails) throws IOException {
        List<Integer> conns = new CopyOnWriteArrayList<>();
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.setExecutor(Executors.newCachedThreadPool());
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            int port = x.getRemoteAddress().getPort();
            synchronized (conns) {
                if (!conns.contains(port)) {
                    conns.add(port);
                }
            }
            int conn = conns.indexOf(port);
            int status = conn == 0 ? 503 : 200;
            seen.add(conn + " " + status);
            byte[] b = (status == 503 ? "{\"type\":\"" + kind + "\",\"status\":503,\"retryable\":true}" : "{}")
                    .getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            if (status == 503) {
                x.getResponseHeaders().add("retry-after-ms", "10");
            }
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        URI url = URI.create("http://127.0.0.1:" + s.getAddress().getPort());
        try (OliviaDbClient c = OliviaDbClient.builder(url)
                .token("t")
                .retries(2)
                .retryFor(java.time.Duration.ZERO)
                .build()) {
            Object body = "GET".equals(method) ? null : Map.of();
            if (fails) {
                assertThrows(OliviaDbException.class, () -> c.request(method, "/v1/x", body));
            } else {
                c.request(method, "/v1/x", body);
            }
        } finally {
            s.stop(0);
        }
        return seen;
    }

    @Test
    void theNextTryAfterANodeThatDoesNotServeIsANewConnection() throws IOException {
        for (String kind : List.of("unavailable", "shutting-down")) {
            for (String method : List.of("GET", "POST")) {
                assertEquals(List.of("0 503", "1 200"), run(kind, method, false), kind + " " + method);
            }
        }
    }

    @Test
    void aBusyNodeKeepsItsConnection() throws IOException {
        assertEquals(List.of("0 503", "0 503", "0 503"), run("busy", "GET", true));
    }
}
