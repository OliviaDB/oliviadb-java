// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Spec {@code sdk-dsl.md} 9, rule 5: a write already sent once without an answer, then refused with 401 and no new
 * token, has an unknown outcome. The server here is a socket that drops the first request and refuses the next.
 */
class TokenUnknownOutcomeTest {
    @Test
    void a401AfterALostAnswerIsAnUnknownOutcome() throws Exception {
        var requests = new AtomicInteger();
        try (var listen = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            var server = new Thread(() -> {
                while (!listen.isClosed()) {
                    try (Socket s = listen.accept()) {
                        String head = head(s.getInputStream());
                        if (head.startsWith("POST") && requests.incrementAndGet() > 1) {
                            s.getOutputStream()
                                    .write(("HTTP/1.1 401 Unauthorized\r\ncontent-type: application/problem+json\r\n"
                                                    + "content-length: 2\r\nconnection: close\r\n\r\n{}")
                                            .getBytes(StandardCharsets.US_ASCII));
                        } else if (!head.startsWith("POST")) {
                            s.getOutputStream()
                                    .write(
                                            ("HTTP/1.1 404 Not Found\r\ncontent-length: 2\r\nconnection: close\r\n\r\n{}")
                                                    .getBytes(StandardCharsets.US_ASCII));
                        }
                    } catch (java.io.IOException closed) {
                        return;
                    }
                }
            });
            server.setDaemon(true);
            server.start();
            var url = URI.create("http://127.0.0.1:" + listen.getLocalPort());
            try (var client =
                    OliviaDbClient.builder(url).tokenSupplier(() -> "the-token").build()) {
                assertThrows(
                        OliviaDbException.OutcomeUnknownException.class,
                        () -> client.requestKeyed("POST", "/v1/aggregates/Box/b", java.util.Map.of(), "k"));
                assertEquals(2, requests.get());
            }
        }
    }

    /** Reads one request whole. */
    private static String head(InputStream in) throws java.io.IOException {
        var head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            int c = in.read();
            if (c < 0) {
                return head.toString();
            }
            head.append((char) c);
        }
        for (String line : head.toString().split("\r\n")) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                in.readNBytes(Integer.parseInt(line.substring(15).trim()));
            }
        }
        return head.toString();
    }
}
