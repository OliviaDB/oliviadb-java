// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void replacedHttpClientsShutDownWithoutWaitingForGc() throws Exception {
        // OliviaDB/oliviadb#1010: connections of a replaced HttpClient must close once its in-flight
        // requests finish, without waiting for GC or OliviaDbClient.close().
        int standbys = 4;
        CountDownLatch standbyClosed = new CountDownLatch(standbys);
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newCachedThreadPool();
        try (ServerSocket server = new ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))) {
            pool.submit(() -> {
                while (!server.isClosed()) {
                    Socket sock;
                    try {
                        sock = server.accept();
                    } catch (IOException e) {
                        break;
                    }
                    int idx = accepted.getAndIncrement();
                    pool.submit(() -> {
                        try (Socket s = sock) {
                            BufferedReader in = new BufferedReader(
                                    new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
                            String line;
                            while ((line = in.readLine()) != null && !line.isEmpty()) {
                                // consume HTTP request headers
                            }
                            OutputStream out = s.getOutputStream();
                            if (idx < standbys) {
                                byte[] body = "{\"type\":\"unavailable\",\"status\":503,\"retryable\":true}"
                                        .getBytes(StandardCharsets.UTF_8);
                                String resp = "HTTP/1.1 503 Service Unavailable\r\n"
                                        + "Content-Type: application/json\r\n"
                                        + "Retry-After-Ms: 5\r\n"
                                        + "Connection: keep-alive\r\n"
                                        + "Content-Length: " + body.length + "\r\n\r\n";
                                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                                out.write(body);
                                out.flush();
                                // Keep socket open until the client shuts down its replaced HttpClient.
                                s.setSoTimeout(5000);
                                try {
                                    while (s.getInputStream().read() != -1) {
                                        // wait for EOF
                                    }
                                } catch (IOException ignored) {
                                    // client closed or reset
                                } finally {
                                    standbyClosed.countDown();
                                }
                            } else {
                                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                                String resp = "HTTP/1.1 200 OK\r\n"
                                        + "Content-Type: application/json\r\n"
                                        + "Connection: keep-alive\r\n"
                                        + "Content-Length: " + body.length + "\r\n\r\n";
                                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                                out.write(body);
                                out.flush();
                            }
                        } catch (IOException ignored) {
                            // socket closed
                        }
                    });
                }
            });
            URI url = URI.create("http://127.0.0.1:" + server.getLocalPort());
            try (OliviaDbClient c = OliviaDbClient.builder(url)
                    .token("t")
                    .retries(standbys + 2)
                    .retryFor(java.time.Duration.ZERO)
                    .build()) {
                c.request("GET", "/v1/x", null);
                // Assert BEFORE c.close() and WITHOUT System.gc().
                assertTrue(
                        standbyClosed.await(3, TimeUnit.SECONDS),
                        "replaced HttpClient connections stayed open (" + standbyClosed.getCount() + " remaining)");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
