// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.Address;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Ref;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.schema.SchemaEmitter;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** Children that share a key: each is read, listed, looked up, changed and deleted at an address of its own. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelTwinsLiveTest {
    static final Class<?>[] CLASSES = {
        TwinShop.class, TwinOrder.class, TwinItem.class, TwinNote.class, TwinTag.class, TwinMark.class
    };

    @TempDir
    static Path dir;

    ModelServer server;
    OliviaDbClient client;
    EntityDb db;

    /** Over the transport under test. */
    EntityDb open() throws Exception {
        return EntityDb.open(client, "twins", 1, CLASSES);
    }

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, SchemaEmitter.emit("twins", 1, CLASSES));
        client = server.client(ModelServer.KEY);
        db = open();
    }

    @AfterAll
    void stop() throws Exception {
        if (server != null) {
            client.close();
            server.close();
        }
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private Address<TwinShop> shop() {
        var shop = new TwinShop(id());
        db.insert(shop);
        return db.ref(TwinShop.class, shop.id);
    }

    @Test
    void aChildBelowOneInsertedInTheSameTransaction() {
        var shop = shop();
        db.transaction(tx -> {
            var item = tx.insertUnder(shop, new TwinItem("i-1", id(), 1, "a"));
            tx.insertUnder(item.address(), new TwinMark("m-1", "x"));
        });
        var refused = assertThrows(
                IllegalStateException.class,
                () -> db.transaction(tx -> {
                    var order = tx.insertUnder(shop, new TwinOrder("o-1", id(), 1, "a"));
                    tx.insertUnder(order.address(), new TwinTag("t-1", "x"));
                }));
        assertTrue(refused.getMessage().contains("mark TwinOrder unique"), refused.getMessage());
        var first = db.insertUnder(shop, new TwinOrder("o-1", id(), 1, "a"));
        db.insertUnder(first.address(), new TwinTag("t-1", "x"));
    }

    @Test
    void twinHitsAreReadChangedAndDeletedAtTheirOwnAddresses() {
        String status = id();
        var shop = shop();
        db.insertUnder(shop, new TwinOrder("o-1", status, 1, "a"));
        db.insertUnder(shop, new TwinOrder("o-1", status, 2, "b"));
        db.insertUnder(shop, new TwinOrder("o-2", status, 3, "c"));
        var repo = db.repository(TwinOrder.class);
        var byStatus = repo.listBy(List.of(TwinOrder_.STATUS, TwinOrder_.AT), List.of(status));
        assertEquals("abc", byStatus.stream().map(o -> o.note).collect(joining()));
        assertEquals("bc", byStatus.from(2L).to(3L).stream().map(o -> o.note).collect(joining()));
        var first = byStatus.limit(2).page();
        assertEquals("ab", first.items().stream().map(o -> o.note).collect(joining()));
        var rest = byStatus.limit(2).after(first.cursor()).page();
        assertEquals("c", rest.items().stream().map(o -> o.note).collect(joining()));
        assertEquals("abc", repo.list(shop).stream().map(o -> o.note).collect(joining()));

        var hits = byStatus.stream().toList();
        var a = Ref.of(hits.get(0));
        var b = Ref.of(hits.get(1));
        var c = Ref.of(hits.get(2));
        assertEquals(3, Set.of(a, b, c).size());
        assertEquals("b", repo.get(b).note);
        hits.get(1).note = "b2";
        db.save(hits.get(1));
        TwinOrder loaded = repo.get(c);
        loaded.note = "c2";
        db.save(loaded);
        db.delete(hits.get(0));
        assertEquals("b2c2", byStatus.stream().map(o -> o.note).collect(joining()));
        assertEquals(Optional.empty(), repo.find(a));
        db.delete(repo.get(b));
        assertEquals("c2", byStatus.stream().map(o -> o.note).collect(joining()));
    }

    @Test
    void uniqueChildHitsAreReadChangedAndDeletedAtTheirOwnAddresses() {
        String status = id();
        var shop = shop();
        db.insertUnder(shop, new TwinItem("i-1", status, 1, "a"));
        db.insertUnder(shop, new TwinItem("i-2", status, 2, "b"));
        db.insertUnder(shop, new TwinItem("i-3", status, 3, "c"));
        var repo = db.repository(TwinItem.class);
        var byStatus = repo.listBy(List.of(TwinItem_.STATUS, TwinItem_.AT), List.of(status));
        assertEquals("abc", byStatus.stream().map(o -> o.note).collect(joining()));
        assertEquals("bc", byStatus.from(2L).to(3L).stream().map(o -> o.note).collect(joining()));
        var first = byStatus.limit(2).page();
        assertEquals("ab", first.items().stream().map(o -> o.note).collect(joining()));
        var rest = byStatus.limit(2).after(first.cursor()).page();
        assertEquals("c", rest.items().stream().map(o -> o.note).collect(joining()));
        assertEquals("abc", repo.list(shop).stream().map(o -> o.note).collect(joining()));

        var hits = byStatus.stream().toList();
        var a = Ref.of(hits.get(0));
        var b = Ref.of(hits.get(1));
        var c = Ref.of(hits.get(2));
        assertEquals(3, Set.of(a, b, c).size());
        assertEquals("b", repo.get(b).note);
        hits.get(1).note = "b2";
        db.save(hits.get(1));
        TwinItem loaded = repo.get(c);
        loaded.note = "c2";
        db.save(loaded);
        db.delete(hits.get(0));
        assertEquals("b2c2", byStatus.stream().map(o -> o.note).collect(joining()));
        assertEquals(Optional.empty(), repo.find(a));
        db.delete(repo.get(b));
        assertEquals("c2", byStatus.stream().map(o -> o.note).collect(joining()));
    }

    @Test
    void anInsertedObjectAndAFetchedChildAreSaved() {
        String status = id();
        var shop = shop();
        var a = new TwinOrder("o-1", status, 1, "a");
        var first = db.insertUnder(shop, a);
        var second = db.insertUnder(shop, new TwinOrder("o-1", status, 2, "b"));
        assertNotEquals(first.address(), second.address());
        a.note = "a2";
        db.save(a);
        var got = db.repository(TwinShop.class).get(shop);
        var fetched =
                db.repository(TwinOrder.class).list(shop).stream().toList().get(1);
        fetched.note = "b2";
        db.save(fetched);
        var byStatus =
                db.repository(TwinOrder.class).listBy(List.of(TwinOrder_.STATUS, TwinOrder_.AT), List.of(status));
        assertEquals("a2b2", byStatus.stream().map(o -> o.note).collect(joining()));
        got.pick = Optional.of(Ref.of(fetched));
        db.save(got);
        var pick = db.repository(TwinShop.class).get(shop).pick.orElseThrow();
        assertEquals(Ref.of(fetched), pick);
        assertEquals("b2", db.repository(TwinOrder.class).get(pick).note);
        db.delete(first.address());
        assertEquals("b2", byStatus.stream().map(o -> o.note).collect(joining()));
    }

    @Test
    void aChildWithoutAKey() {
        var shop = shop();
        var a = new TwinNote("a");
        db.insertUnder(shop, a);
        db.insertUnder(shop, new TwinNote("b"));
        a.text = "a2";
        db.save(a);
        var repo = db.repository(TwinNote.class);
        var b = Ref.of(repo.list(shop).stream().toList().get(1));
        assertEquals("b", repo.get(b).text);
        db.delete(repo.get(b));
        assertEquals("a2", repo.list(shop).stream().map(n -> n.text).collect(joining()));
    }

    @Test
    void twoChildrenWithOneKeyInOneTransaction() {
        String status = id();
        var shop = shop();
        String key = id();
        db.runTxn(TxnOptions.key(key), tx -> {
            tx.insertUnder(shop, new TwinOrder("o-1", status, 1, "a"));
            tx.insertUnder(shop, new TwinOrder("o-1", status, 2, "b"));
        });
        var byStatus =
                db.repository(TwinOrder.class).listBy(List.of(TwinOrder_.STATUS, TwinOrder_.AT), List.of(status));
        assertEquals("ab", byStatus.stream().map(o -> o.note).collect(joining()));
        var stored = db.txnResult(key).orElseThrow().receipts();
        assertNotEquals(stored.get(0).address(), stored.get(1).address());
    }
}
