// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.spring.client.DuplicateIndexKeyException;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * OliviaDB/oliviadb#326: a {@code save} that a unique index refuses (409 {@code unique-index}, core {@code
 * docs/network-api.md}, "Problem documents") is the {@link DuplicateIndexKeyException} itself, not a plain
 * "the key exists, use upsert": the node's own key is free.
 */
public class SaveConflictTest {
    @Test
    void aUniqueIndexRefusalOfSaveKeepsItsType() throws IOException {
        byte[] problem =
                ("{\"type\":\"https://oliviadb.com/problems/conflict\",\"status\":409,\"reason\":\"unique-index\","
                                + "\"index\":\"shelf_label\",\"existing\":\"Shelf/other\",\"detail\":\"unique index\"}")
                        .getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("content-type", "application/problem+json");
            exchange.sendResponseHeaders(409, problem.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(problem);
            }
        });
        server.start();
        try {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
                    .withUserConfiguration(AggregatePlainProfileTest.Repositories.class)
                    .withPropertyValues(
                            "oliviadb.client.url=http://127.0.0.1:"
                                    + server.getAddress().getPort(),
                            "oliviadb.client.api-key=fixture")
                    .run(ctx -> {
                        var shelves = ctx.getBean(AggregatePlainProfileTest.PlainShelves.class);
                        assertThatThrownBy(() ->
                                        shelves.save(new AggregateRepositoryContractTest.Shelf("s1", "taken", 1, null)))
                                .isInstanceOf(DuplicateIndexKeyException.class)
                                .satisfies(e -> org.assertj.core.api.Assertions.assertThat(
                                                ((DuplicateIndexKeyException) e).index())
                                        .isEqualTo("shelf_label"));
                    });
        } finally {
            server.stop(0);
        }
    }
}
