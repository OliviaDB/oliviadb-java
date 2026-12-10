// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The typed requests against a stub of the network API that records what it was asked: the default
 * limit of a granted listing (issue 34), the unique lookup's hit (issue 42), references (issue 33),
 * and the runtime interface check of generated code (issue 37).
 */
class TypedRequestsTest {
    private HttpServer server;
    private final AtomicReference<String> asked = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private Db db(String answer) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            asked.set(x.getRequestURI().toString());
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("content-type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        return new Db(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
    }

    /** A listing a profile grants with {@code limit 50}, as generated code writes it. */
    record Limited(Path path) implements CollPath<RowTest.Account, Void>, CanList {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }

        @Override
        public Integer grantLimit() {
            return 50;
        }
    }

    /** A listing the profile grants without a limit. */
    record Unlimited(Path path) implements CollPath<RowTest.Account, Void>, CanList {
        @Override
        public ModelType<RowTest.Account> type() {
            return RowTest.ACCOUNT;
        }
    }

    @Test
    void aListingAsksForTheGrantsLimit() throws Exception {
        Db db = db("{\"nodes\":[],\"version\":3}");
        db.list(new Limited(Path.root("Account"))).send();
        assertTrue(asked.get().contains("limit=50"), asked.get());
        db.list(new Limited(Path.root("Account"))).limit(10).send();
        assertTrue(asked.get().contains("limit=10"), asked.get());
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> db.list(new Limited(Path.root("Account"))).limit(51));
        assertTrue(e.getMessage().contains("at most 50"), e.getMessage());
        db.list(new Unlimited(Path.root("Account"))).send();
        assertFalse(asked.get().contains("limit="), asked.get());
        db.list(new Unlimited(Path.root("Account"))).limit(500).send();
        assertTrue(asked.get().contains("limit=500"), asked.get());
    }

    @Test
    void aUniqueLookupGivesThePathOfTheNodeTheIndexFound() throws Exception {
        Db db = db(
                "{\"index\":\"entry_by_ref\",\"results\":[{\"path\":\"Account/A-1/Entry/5\",\"record\":\"Account/A-1\","
                        + "\"root\":{\"type\":\"Account\",\"path\":\"Account/A-1\",\"layout\":\"sha256:a\","
                        + "\"key\":{\"number\":\"A-1\"},\"fields\":{\"next_seq\":6}}}],\"version\":9}");
        Optional<LookupHit<RowTest.Account>> hit =
                db.lookup(Unique.of("entry_by_ref", RowTest.ACCOUNT, "seq-5")).send();
        assertEquals("Account/A-1/Entry/5", hit.orElseThrow().path());
        assertEquals("Account/A-1", hit.get().record());
        assertEquals("A-1", hit.get().root().number());
        Db none = db("{\"index\":\"entry_by_ref\",\"results\":[],\"version\":9}");
        assertTrue(none.lookup(Unique.of("entry_by_ref", RowTest.ACCOUNT, "x"))
                .send()
                .isEmpty());
    }

    @Test
    void aReferenceIsTheKeyOfItsTarget() {
        NodePath<RowTest.Account> c1 = new NodePath<>() {
            @Override
            public Path path() {
                return Path.root("Customer").level("C1");
            }

            @Override
            public ModelType<RowTest.Account> type() {
                return RowTest.ACCOUNT;
            }
        };
        assertEquals("C1", Ref.to(c1).text());
        NodePath<RowTest.Account> note = new NodePath<>() {
            @Override
            public Path path() {
                return Path.root("Customer").level("C1").child("Note").level("~02");
            }

            @Override
            public ModelType<RowTest.Account> type() {
                return RowTest.ACCOUNT;
            }
        };
        assertEquals("C1/~02", Ref.to(note).text());
        assertTrue(new Ref<>("").isNone());
    }

    @Test
    void generatedCodeOfAnotherRuntimeInterfaceFailsWhenItLoads() {
        assertEquals(ModelType.RUNTIME_ABI, ModelType.requireRuntime("0.4.0", ModelType.RUNTIME_ABI));
        IllegalStateException e = assertThrows(
                IllegalStateException.class, () -> ModelType.requireRuntime("0.9.0", ModelType.RUNTIME_ABI + 1));
        assertTrue(e.getMessage().contains("oliviadb 0.9.0"), e.getMessage());
        assertTrue(e.getMessage().contains("interface " + ModelType.RUNTIME_ABI), e.getMessage());
    }

    @Test
    void aTransactionReturnsItsValueAndEveryOperationsPath() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            x.getRequestBody().readAllBytes();
            boolean first = calls.incrementAndGet() == 1;
            byte[] b = (first
                            ? "{\"type\":\"conflict\",\"detail\":\"changed\"}"
                            : "{\"version\":12,\"results\":[{\"op\":\"insert\",\"path\":\"Customer/C1/Note/~02\"},"
                                    + "{\"op\":\"update\",\"path\":\"Customer/C1\"}]}")
                    .getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(first ? 412 : 200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        Db db = new Db(OliviaDbClient.builder(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .apiKey("k")
                .build());
        java.util.concurrent.atomic.AtomicInteger runs = new java.util.concurrent.atomic.AtomicInteger();
        Written.Done<String> done = db.txnValue(t -> {
            t.ops.add(Conn.object().put("op", "noop"));
            return "run " + runs.incrementAndGet();
        });
        assertEquals("run 2", done.value(), "the value of the run that was sent");
        assertEquals(12, done.written().version());
        assertEquals(2, done.written().results().size());
        assertEquals("02", done.written().results().get(0).ordinal());
        assertEquals("Customer/C1/Note/~02", done.written().results().get(0).path());
        assertNull(done.written().results().get(1).ordinal());
        assertEquals("update", done.written().results().get(1).op());
    }
}
