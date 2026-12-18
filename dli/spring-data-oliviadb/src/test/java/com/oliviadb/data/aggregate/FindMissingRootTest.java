// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#249 with #327: the template raises Spring's data access exceptions
 * ({@code DataRetrievalFailureException} for a 404), so a repository's {@code findById} must read
 * that as "no such root" and answer empty, as the server's 404 on a plain read does. The server
 * here answers every request 404 with a problem body; the exceptions of Spring Framework's
 * "Consistent Exception Hierarchy" are those the template raises.
 */
class FindMissingRootTest {
    record ReadColl() implements CollPath<Shelf, NewShelf>, CanList {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    record AppendColl() implements CollPath<Shelf, NewShelf>, CanList, CanInsert {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    private static void against404(
            java.util.function.Consumer<SimpleAggregateRepository<Shelf, String>> body, boolean append)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] json =
                    "{\"type\":\"https://olivia-db.com/problems/not-found\",\"title\":\"Not Found\",\"status\":404,\"detail\":\"Shelf/s1: not found\"}"
                            .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
            exchange.sendResponseHeaders(404, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        server.start();
        try (OliviaDbClient client = OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("x")
                .build()) {
            Db db = new Db(client);
            AggregateMapping<Shelf, String> mapping = append
                    ? AggregateMapping.appendOnly(
                            Shelf.class,
                            String.class,
                            "id",
                            Shelf::id,
                            Shelf::key,
                            new AppendColl(),
                            r -> new NewShelf(r.id(), r.label(), r.count()))
                    : AggregateMapping.readOnly(Shelf.class, String.class, "id", Shelf::id, Shelf::key, new ReadColl());
            body.accept(new SimpleAggregateRepository<>(
                    mapping, new AggregateTemplate<>(db), new AggregateTransactionManager(db)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void findByIdOfAMissingRootIsEmptyOnAnAppendOnlyMapping() throws Exception {
        against404(r -> assertThat(r.findById("s1")).isEmpty(), true);
    }

    @Test
    void findByIdOfAMissingRootIsEmptyOnAReadOnlyMapping() throws Exception {
        against404(r -> assertThat(r.findById("s1")).isEmpty(), false);
    }
}
