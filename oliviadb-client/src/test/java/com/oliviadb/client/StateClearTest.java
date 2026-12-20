// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#538: {@code stateClear} is one {@code state_delete} with {@code all}; a server
 * of an earlier release refuses the argument with 422 and gets a delete per document.
 */
class StateClearTest {
    private static List<String> run(boolean takesAll, long[] result) throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> {
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(x.getRequestURI().getPath() + " " + body);
            int status = 200;
            String answer;
            if (x.getRequestURI().getPath().equals("/v1/state/list")) {
                answer = "{\"items\":[{\"key\":\"a\"},{\"key\":\"b\"}],\"next\":null}";
            } else if (body.contains("\"all\"")) {
                if (takesAll) {
                    answer = "{\"deleted\":2}";
                } else {
                    status = 422;
                    answer = "{\"type\":\"about:blank\",\"title\":\"x\","
                            + "\"detail\":\"state_delete: unknown argument `all`\",\"retryable\":false}";
                }
            } else {
                answer = "{\"deleted\":1}";
            }
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        s.start();
        try {
            OliviaDbClient c = OliviaDbClient.builder(
                            URI.create("http://127.0.0.1:" + s.getAddress().getPort()))
                    .apiKey("k")
                    .build();
            result[0] = c.stateClear(List.of("s"));
        } finally {
            s.stop(0);
        }
        return new ArrayList<>(seen);
    }

    @Test
    void oneRequestWithAll() throws Exception {
        long[] n = new long[1];
        List<String> seen = run(true, n);
        assertEquals(2, n[0]);
        assertEquals(List.of("/v1/state/delete {\"namespace\":[\"s\"],\"all\":true}"), seen);
    }

    @Test
    void anOlderServerGetsADeletePerDocument() throws Exception {
        long[] n = new long[1];
        List<String> seen = run(false, n);
        assertEquals(2, n[0]);
        assertEquals(4, seen.size(), seen.toString());
        assertTrue(seen.get(3).contains("\"key\":\"b\"") && !seen.get(3).contains("prefix"), seen.toString());
    }
}
