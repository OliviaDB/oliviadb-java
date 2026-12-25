// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The HTTP catch-up publisher resumes as a change stream does (spec {@code sdk-dsl.md} 8): a
 * retryable 503 is asked again from the same position, a 410 is {@code PositionExpiredException}.
 * The server's answers are written from the spec.
 */
class ChangePagesTest {
    /** Subscribes to a publisher over a server that gives these answers; returns what ended it. */
    private static Throwable run(List<String> asked, int[] statuses, String[] bodies) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            int i = asked.size();
            asked.add(x.getRequestURI().getQuery());
            byte[] body = bodies[i].getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(statuses[i], body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        try (var client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .retries(0)
                .build()) {
            var end = new CompletableFuture<Throwable>();
            CanWatch<Object> watch = new CanWatch<>() {
                @Override
                public Path path() {
                    return Path.root("Account").level("*");
                }

                @Override
                public java.util.Map<String, ModelType<? extends Object>> watchTypes() {
                    return java.util.Map.of();
                }
            };
            new HttpDb(client) {}.watch(watch).from("p0").publisher().subscribe(new Flow.Subscriber<>() {
                @Override
                public void onSubscribe(Flow.Subscription s) {
                    s.request(1);
                }

                @Override
                public void onNext(Change<Object> change) {}

                @Override
                public void onError(Throwable e) {
                    end.complete(e);
                }

                @Override
                public void onComplete() {
                    end.complete(null);
                }
            });
            return end.get(30, TimeUnit.SECONDS);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aBusyServerIsAskedAgainFromTheSamePosition() throws Exception {
        var asked = new CopyOnWriteArrayList<String>();
        String busy = "{\"type\":\"https://olivia-db.com/problems/busy\",\"status\":503,\"retryable\":true}";
        Throwable end = run(asked, new int[] {503, 503, 503, 200, 200, 200, 200, 200}, new String[] {
            busy, busy, busy, "{\"changes\":[],\"position\":\"p0\"}", "", "", "", ""
        });
        assertEquals(null, end);
        assertEquals(true, asked.stream().allMatch(q -> q.contains("from=p0")), asked.toString());
    }

    @Test
    void aPositionThatExpiredIsNamedAndNotRetried() throws Exception {
        var asked = new CopyOnWriteArrayList<String>();
        Throwable end = run(asked, new int[] {410}, new String[] {
            "{\"type\":\"https://olivia-db.com/problems/gone\",\"status\":410}"
        });
        var expired = assertInstanceOf(OliviaDbException.PositionExpiredException.class, end);
        assertEquals(java.util.Optional.of("p0"), expired.position());
        assertEquals(1, asked.size());
    }
}
