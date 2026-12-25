// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A redirect is an error that names the status and the Location: never followed and never taken
 * as success. A node's {@code oliviadb-primary} header that is no URL does not end the retries.
 */
class RedirectTest {
    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(s -> s.stop(0));
    }

    private URI node(int status, Map<String, String> headers, String answer, AtomicInteger followed)
            throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        TestServers.noCapabilities(s);
        s.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean there = x.getRequestURI().getPath().startsWith("/elsewhere");
            if (there) {
                followed.incrementAndGet();
            }
            byte[] b = (there ? "{}" : answer).getBytes(StandardCharsets.UTF_8);
            if (!there) {
                headers.forEach(x.getResponseHeaders()::add);
            }
            x.sendResponseHeaders(there ? 200 : status, b.length == 0 ? -1 : b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        servers.add(s);
        return URI.create("http://127.0.0.1:" + s.getAddress().getPort());
    }

    @Test
    void aRedirectIsAnError() throws Exception {
        AtomicInteger followed = new AtomicInteger();
        for (int status : new int[] {301, 302, 303, 307, 308}) {
            URI url = node(status, Map.of("location", "/elsewhere"), "", followed);
            OliviaDbClient c = OliviaDbClient.builder(url)
                    .apiKey("k")
                    .retries(0)
                    .retryFor(Duration.ZERO)
                    .build();
            for (String method : new String[] {"POST", "GET"}) {
                OliviaDbException e = assertThrows(
                        OliviaDbException.class,
                        () -> c.request(method, "/v1/state/put", "POST".equals(method) ? Map.of() : null));
                assertEquals(status, e.status());
                assertTrue(e.getMessage().contains("/elsewhere"), e.getMessage());
            }
        }
        assertEquals(0, followed.get());
    }

    @Test
    void aPrimaryHeaderThatIsNoUrlDoesNotStopTheRetries() throws Exception {
        AtomicInteger followed = new AtomicInteger();
        String refusal = "{\"type\":\"unavailable\",\"status\":503,\"detail\":\"d\",\"retryable\":true}";
        URI standby = node(503, Map.of("oliviadb-primary", "http://not a url"), refusal, followed);
        URI primary = node(200, Map.of(), "{\"ok\":true}", followed);
        OliviaDbClient c =
                OliviaDbClient.builder(List.of(standby, primary)).apiKey("k").build();
        assertTrue(c.request("POST", "/v1/state/put", Map.of()).path("ok").asBoolean());
    }
}
