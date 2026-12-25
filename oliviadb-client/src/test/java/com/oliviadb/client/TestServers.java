// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.sun.net.httpserver.HttpServer;
import java.nio.charset.StandardCharsets;

/** What the servers written in the tests share. */
public final class TestServers {
    private TestServers() {}

    /**
     * {@code GET /v1/capabilities}, asked once before the first write (see {@link TxnIdTest}): a server
     * without transaction handles. Not one of the requests a test counts.
     */
    public static void noCapabilities(HttpServer server) {
        server.createContext("/v1/capabilities", x -> {
            byte[] out = "{\"features\":[],\"limits\":{}}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
    }
}
