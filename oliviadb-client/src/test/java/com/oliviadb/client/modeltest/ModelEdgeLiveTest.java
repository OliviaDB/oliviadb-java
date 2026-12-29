// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.DecodeException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.NotLoadedException;
import com.oliviadb.client.model.OutcomeUnknownException;
import com.oliviadb.client.model.Receipt;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.schema.SchemaEmitter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** Keys the server assigns, a profile that keeps no result for a key, and values the class cannot hold. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelEdgeLiveTest {
    @TempDir
    static Path dir;

    private static final Class<?>[] CLASSES = {Box.class, Slip.class, Gauge.class};

    private ModelServer server;
    private OliviaDbClient app;
    private OliviaDbClient keeper;
    private NativePool pool;

    private static String schema() {
        String profile = """
                  consistency strong, as_of allowed
                  %s
                  txn scope cross max 16 records
                  get    Box/{id}/**
                  get    Gauge/{id}
                  list   Box/{id}/Slip limit 100
                  insert Box
                  insert Box/{id}/Slip
                  insert Gauge
                """;
        return SchemaEmitter.emit("edge", 1, CLASSES)
                        .replace("[seq: int64]", "[seq: int64 auto per_parent]")
                        .replace("1 count: int32", "1 count: int64")
                        .replace("CLOSED = \"C\" }", "CLOSED = \"C\", ZED = \"Z\" }")
                + "\nprofile app for service \"app\" {\n" + profile.formatted("") + "}\n"
                + "\nprofile keeper for service \"keeper\" {\n" + profile.formatted("idempotency keep 1d") + "}\n";
    }

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, schema());
        app = server.client(ModelServer.KEY);
        keeper = server.client(ModelServer.KEEPER_KEY);
    }

    @AfterAll
    void stop() throws Exception {
        if (pool != null) {
            pool.close();
        }
        if (server != null) {
            app.close();
            keeper.close();
            server.close();
        }
    }

    private static EntityDb open(com.oliviadb.client.JsonTransport t) {
        return EntityDb.open(t, "edge", 1, CLASSES);
    }

    private EntityDb overNative(String key) {
        Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
        if (pool != null) {
            pool.close();
        }
        pool = NativePool.tls(
                List.of(server.nativeHost + ":" + server.nativePort),
                new NativeClient.TlsOptions().caFile(server.ca),
                "token",
                key,
                2);
        return EntityDb.open(pool, "edge", 1, CLASSES);
    }

    private void assignsKeys(EntityDb db, String id) {
        db.insert(new Box(id, "n"));
        var box = db.ref(Box.class, id);
        assertEquals(
                box.child(Slip.class, 1L),
                db.insertUnder(box, new Slip(null, "a")).address());
        assertEquals(
                box.child(Slip.class, 2L),
                db.insertUnder(box, new Slip(null, "b")).address());
        var held = new AtomicReference<Receipt<Slip>>();
        db.runTxn(tx -> {
            held.set(tx.insertUnder(box, new Slip(null, "c")));
            assertThrows(NotLoadedException.class, () -> held.get().address());
        });
        assertEquals(box.child(Slip.class, 3L), held.get().address());
        assertEquals(
                "c", db.repository(Slip.class).get(box.child(Slip.class, 3L)).text());
    }

    @Test
    void theServerAssignsTheKeyAndTheReceiptNamesIt() {
        assignsKeys(open(keeper), "assigned");
    }

    @Test
    void overTheNativeProtocolTooTheReceiptNamesTheAssignedKey() {
        assignsKeys(overNative(ModelServer.KEEPER_KEY), "assigned-native");
    }

    @Test
    void anInsertWithAnAssignedKeyWhoseAnswerIsLostIsAppliedOnce() {
        var lossy = new LossyTransport(keeper);
        EntityDb db = open(lossy);
        db.insert(new Box("assigned-lost", "n"));
        var box = db.ref(Box.class, "assigned-lost");
        lossy.writes.clear();
        lossy.lose.set(1);
        var receipt = db.insertUnder(box, new Slip(null, "a"));
        assertEquals(box.child(Slip.class, 1L), receipt.address());
        assertEquals(2, lossy.writes.size());
        assertEquals(lossy.writes.get(0), lossy.writes.get(1));
        var texts = new ArrayList<String>();
        db.repository(Slip.class).list(box).forEach(s -> texts.add(s.text()));
        assertEquals(List.of("a"), texts);
    }

    /** A server of before 0.7.1: no capability {@code catalog.fields}, so the catalog tells nothing of keys. */
    private static JsonTransport withoutCatalogFields(JsonTransport server) {
        return new JsonTransport() {
            @Override
            public JsonNode request(String method, String path, Object body) {
                JsonNode answer = server.request(method, path, body);
                if ("/v1/capabilities".equals(path)) {
                    var features = ((ObjectNode) answer).withArray("features");
                    for (int i = features.size() - 1; i >= 0; i--) {
                        if (features.get(i).asText().equals("catalog.fields")) {
                            features.remove(i);
                        }
                    }
                }
                return answer;
            }

            @Override
            public JsonNode requestKeyed(String method, String path, Object body, String key) {
                return server.requestKeyed(method, path, body, key);
            }

            @Override
            public JsonNode requestHandled(String method, String path, Object body, String txnId) {
                return server.requestHandled(method, path, body, txnId);
            }
        };
    }

    @Test
    void theCatalogSaysThatAProfileKeepsNoResultAndNoKeyIsMade() {
        var lossy = new LossyTransport(app);
        EntityDb db = open(lossy);
        db.insert(new Box("unkept-0", "n"));
        assertEquals(1, lossy.writes.size());
        assertTrue(lossy.writes.get(0).endsWith(" null"), lossy.writes.get(0));
    }

    @Test
    void aServerOfBefore071TellsThatItKeepsNoResultByItsRefusalAndNoMoreKeysAreMade() {
        var lossy = new LossyTransport(app);
        EntityDb db = open(withoutCatalogFields(lossy));
        db.insert(new Box("unkept-1", "n"));
        // Refused with the SDK's key, then sent once more without one.
        assertEquals(2, lossy.writes.size());
        assertTrue(!lossy.writes.get(0).endsWith(" null"), lossy.writes.get(0));
        assertTrue(lossy.writes.get(1).endsWith(" null"), lossy.writes.get(1));
        lossy.writes.clear();
        db.insert(new Box("unkept-2", "n"));
        db.runTxn(tx -> {
            tx.insert(new Box("unkept-3", "n"));
        });
        assertEquals(2, lossy.writes.size());
        assertTrue(lossy.writes.stream().noneMatch(w -> w.contains("idempotency_key")), lossy.writes.toString());
        assertTrue(lossy.writes.get(0).endsWith(" null"), lossy.writes.get(0));
        for (String id : List.of("unkept-1", "unkept-2", "unkept-3")) {
            assertNotNull(db.repository(Box.class).get(db.ref(Box.class, id)));
        }
        // With no key an unknown outcome is not sent again.
        lossy.writes.clear();
        lossy.lose.set(1);
        var unknown = assertThrows(OutcomeUnknownException.class, () -> db.insert(new Box("unkept-4", "n")));
        assertTrue(unknown.key().isEmpty(), unknown.key().toString());
        assertEquals(1, lossy.writes.size());
        assertNotNull(db.repository(Box.class).get(db.ref(Box.class, "unkept-4")));
    }

    @Test
    void theApplicationsKeyIsNeverDropped() {
        var lossy = new LossyTransport(app);
        EntityDb db = open(lossy);
        var refused = assertThrows(
                OliviaDbException.class,
                () -> db.runTxn(TxnOptions.key("mine"), tx -> {
                    tx.insert(new Box("mine", "n"));
                }));
        assertEquals(422, refused.status());
        assertTrue(db.repository(Box.class).find(db.ref(Box.class, "mine")).isEmpty());
    }

    private void raw(String id, long count, String status, long load) {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        ObjectNode op = body.putArray("ops").addObject().put("op", "insert").put("path", "Gauge/" + id);
        op.putObject("fields").put("count", count).put("status", status).put("load", load);
        app.request("POST", "/v1/txn", body);
    }

    private void cannotRead(EntityDb db, String id, String field) {
        var e = assertThrows(
                DecodeException.class, () -> db.repository(Gauge.class).get(db.ref(Gauge.class, id)));
        assertTrue(e.getMessage().contains(field), e.getMessage());
    }

    private void decodes(EntityDb db, String prefix) {
        raw(prefix + "-fits", -3, "CLOSED", 100);
        raw(prefix + "-code", 1, "ZED", 1);
        raw(prefix + "-range", 5_000_000_000L, "ACTIVE", 1);
        raw(prefix + "-checked", 1, "ACTIVE", 101);
        Gauge fits = db.repository(Gauge.class).get(db.ref(Gauge.class, prefix + "-fits"));
        assertEquals(-3, fits.count());
        assertEquals(Status.CLOSED, fits.status());
        assertEquals(new Gauge.Percent(100), fits.load());
        // A code with no member, a number the class's type cannot hold, a value its constructor refuses.
        cannotRead(db, prefix + "-code", "status");
        cannotRead(db, prefix + "-range", "count");
        cannotRead(db, prefix + "-checked", "load");
    }

    @Test
    void aStoredValueTheClassCannotHoldIsADecodeErrorNamingTheField() {
        decodes(open(app), "http");
    }

    @Test
    void overTheNativeProtocolTooAStoredValueIsADecodeError() {
        decodes(overNative(ModelServer.KEY), "native");
    }
}
