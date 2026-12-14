// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A body the server refuses (413) is a 413, not "may have been applied" (OliviaDB/oliviadb#175,
 * the point of #167). The stub answers and closes before it has read the body, as a server with a
 * body limit does; the client's send then fails with a broken pipe or a reset, and the answer is
 * still there. The rule is the network API's retry contract (core {@code docs/network-api.md},
 * "Errors"): an answer that says "not done" ends the request; with no answer the failure stands.
 */
class BigBodyTest {
    private static final String PROBLEM = "{\"type\":\"https://olivia-db.com/problems/payload-too-large\","
            + "\"title\":\"too large\",\"detail\":\"body\",\"retryable\":false}";
    private ServerSocket srv;

    @AfterEach
    void stop() throws IOException {
        if (srv != null) {
            srv.close();
        }
    }

    private URI refusing(boolean answer) throws IOException {
        srv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (true) {
                try (Socket c = srv.accept()) {
                    var in = c.getInputStream();
                    StringBuilder head = new StringBuilder();
                    while (!head.toString().endsWith("\r\n\r\n")) {
                        int b = in.read();
                        if (b < 0) {
                            break;
                        }
                        head.append((char) b);
                    }
                    if (answer) {
                        byte[] p = PROBLEM.getBytes(StandardCharsets.UTF_8);
                        c.getOutputStream()
                                .write(("HTTP/1.1 413 Payload Too Large\r\nContent-Type: application/problem+json\r\n"
                                                + "Connection: close\r\nContent-Length: " + p.length + "\r\n\r\n"
                                                + PROBLEM)
                                        .getBytes(StandardCharsets.UTF_8));
                    }
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return URI.create("http://127.0.0.1:" + srv.getLocalPort());
    }

    private static Map<String, Object> big() {
        return Map.of("namespace", java.util.List.of("big"), "key", "k", "value", "x".repeat(8_000_000));
    }

    private OliviaDbClient client(URI u) {
        return OliviaDbClient.builder(java.util.List.of(u))
                .apiKey("k")
                .timeout(Duration.ofSeconds(5))
                .retries(1)
                .build();
    }

    @Test
    void aRefusalIsReadBeforeTheSendFailureCounts() throws Exception {
        OliviaDbClient c = client(refusing(true));
        OliviaDbException e = assertThrows(OliviaDbException.class, () -> c.post("/v1/state/put", big()));
        assertFalse(e instanceof OliviaDbException.OutcomeUnknownException, e.toString());
        assertEquals(413, e.status());
    }

    @Test
    void noAnswerStaysUnknown() throws Exception {
        OliviaDbClient c = client(refusing(false));
        assertThrows(OliviaDbException.OutcomeUnknownException.class, () -> c.post("/v1/state/put", big()));
    }
}
