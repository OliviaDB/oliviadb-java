// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** {@code Builder.node}: a further node, reached when the first is not there (OliviaDB/oliviadb#1164). */
class FurtherNodeTest {
    @Test
    void aFurtherNodeIsReached() throws Exception {
        URI dead;
        try (var s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            dead = URI.create("http://127.0.0.1:" + s.getLocalPort());
        }
        HttpServer node = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        node.createContext("/", exchange -> {
            byte[] body = "{\"node\": \"further\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        node.start();
        var further = URI.create("http://127.0.0.1:" + node.getAddress().getPort());
        try (var client = OliviaDbClient.builder(dead).node(further).apiKey("k").build()) {
            assertEquals(
                    "further",
                    client.request("GET", "/readyz", null).path("node").asText());
        } finally {
            node.stop(0);
        }
    }
}
