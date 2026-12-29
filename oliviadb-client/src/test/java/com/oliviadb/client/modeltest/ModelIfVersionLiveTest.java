// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.Address;
import com.oliviadb.client.model.AlreadyCommittedException;
import com.oliviadb.client.model.ConcurrentUpdateException;
import com.oliviadb.client.model.DuplicateWriteException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.EntityVersion;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.SchemaEmitter;
import com.oliviadb.client.v2.Version;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ifVersion} of {@code save}, {@code update} and {@code delete}: write only if the node was not written since a
 * version the caller read earlier (the {@code ETag} of a former request). The expected values follow from
 * {@code native-protocol.md} 4.11 and from the writes each test makes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelIfVersionLiveTest {
    @Child(parent = Member.class, unique = true)
    static class Loan {
        @Key(type = "string(8)")
        String n;

        @Field(number = 1, type = "string(40)")
        String title;

        @EntityVersion
        Version version;

        Loan() {}
    }

    @Aggregate
    static class Member {
        @Key(type = "string(40)")
        String id;

        @Field(number = 1, type = "string(40)")
        String name;

        @ChildCollection
        com.oliviadb.client.model.Children<Loan> loans;

        @EntityVersion
        Version version;

        Member() {}

        Member(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private static final Class<?>[] CLASSES = {Member.class, Loan.class};

    @TempDir
    static Path dir;

    ModelServer server;
    private OliviaDbClient client;
    private EntityDb db;
    private String id;
    private Address<Member> at;
    /** What a first request shows and hands out as its ETag. */
    private Version etag;

    EntityDb open() {
        client = server.client(ModelServer.KEY);
        return EntityDb.open(client, "ifv", 1, CLASSES);
    }

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, SchemaEmitter.emit("ifv", 1, CLASSES) + """

                profile app for service "app" {
                  idempotency keep 1d
                  txn scope cross max 8 records
                  get    Member/{id}/**
                  insert Member
                  insert Member/{id}/Loan
                  update Member/{id}
                  update Member/{id}/Loan/{n}
                  delete Member/{id}
                }
                """);
        db = open();
    }

    @AfterAll
    void stop() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.close();
        }
    }

    @BeforeEach
    void member() {
        id = UUID.randomUUID().toString().replace("-", "");
        at = db.ref(Member.class, id);
        db.insert(new Member(id, "Ada"));
        etag = Version.parse(load().version.toString());
    }

    private Member load() {
        return db.repository(Member.class).get(at);
    }

    private void otherWritesTheNode() {
        Member m = load();
        m.name += "!";
        db.save(m);
    }

    /** Each way to write with a version, by name. */
    private void forEachWrite(BiConsumer<String, java.util.function.Consumer<Version>> test) {
        for (var name : List.of("save", "update", "delete", "delete loaded")) {
            member();
            test.accept(name, since -> {
                Member m = load();
                switch (name) {
                    case "save" -> {
                        m.name = "Grace";
                        db.save(m, since);
                    }
                    case "update" -> db.update(m, new Member(id, "Grace"), since);
                    case "delete" -> db.delete(at, since);
                    default -> db.delete(m, since);
                }
            });
        }
    }

    @Test
    void aWriteOfAnotherNodeDoesNotRefuse() {
        forEachWrite((name, write) -> {
            db.insert(new Member(id + "x", "someone else"));
            write.accept(etag);
        });
    }

    @Test
    void aWriteOfTheNodeInBetweenIsAConcurrentUpdate() {
        forEachWrite((name, write) -> {
            otherWritesTheNode();
            assertThrows(ConcurrentUpdateException.class, () -> write.accept(etag), name);
            assertEquals("Ada!", load().name);
        });
    }

    @Test
    void aSaveThatChangesNothingIsCheckedToo() {
        db.save(load(), etag);
        otherWritesTheNode();
        assertThrows(ConcurrentUpdateException.class, () -> db.save(load(), etag));
    }

    @Test
    void childrenAndParentsAreSeparateNodes() {
        var loan = new Loan();
        loan.n = "1";
        loan.title = "Emma";
        db.insertUnder(at, loan);
        Member m = load();
        m.name = "Grace";
        db.save(m, etag);
        var loanAt = at.child(Loan.class, "1");
        Version since = db.repository(Loan.class).get(loanAt).version;
        otherWritesTheNode();
        Loan read = db.repository(Loan.class).get(loanAt);
        read.title = "Persuasion";
        db.save(read, since);
    }

    @Test
    void aVersionOlderThanTheServerKeepsIsRefused() {
        forEachWrite((name, write) -> {
            var refused = assertThrows(ConcurrentUpdateException.class, () -> write.accept(Version.parse("1")), name);
            assertEquals(410, refused.status(), name);
            assertEquals("Ada", load().name);
        });
    }

    @Test
    void aNodeDeletedAndMadeAgainIsRefused() {
        Version first = etag;
        forEachWrite((name, write) -> {
            db.delete(at);
            db.insert(new Member(id, "Ada"));
            assertThrows(ConcurrentUpdateException.class, () -> write.accept(etag), name);
        });
        assertEquals(first.getClass(), Version.class);
    }

    private void rename(Version since, AtomicInteger runs, Runnable between) {
        db.runTxn(tx -> {
            int run = runs.incrementAndGet();
            Member m = tx.get(at);
            if (run == 1) {
                between.run();
            }
            m.name = "Grace";
            tx.save(m, since);
        });
    }

    @Test
    void aRetriedTransactionKeepsTheCallersVersion() {
        var other = db.ref(Member.class, id + "y");
        db.insert(new Member(id + "y", "other"));
        var runs = new AtomicInteger();
        db.runTxn(tx -> {
            tx.get(other);
            Member m = tx.get(at);
            if (runs.incrementAndGet() == 1) { // a node the run read, not the one the version guards
                Member seen = db.repository(Member.class).get(other);
                seen.name = "changed";
                // outside this transaction: on a thread of its own
                java.util.concurrent.CompletableFuture.runAsync(() -> db.save(seen))
                        .join();
            }
            m.name = "Grace";
            tx.save(m, etag);
        });
        assertEquals(2, runs.get());
        assertEquals("Grace", load().name);
    }

    @Test
    void aRunTheVersionRefusesIsNotRepeated() {
        otherWritesTheNode();
        var runs = new AtomicInteger();
        assertThrows(ConcurrentUpdateException.class, () -> rename(etag, runs, () -> {}));
        assertEquals(1, runs.get());
        // Written while the first run was under way: the second run reads it and is still refused.
        runs.set(0);
        Version since = load().version;
        Runnable writes = () -> java.util.concurrent.CompletableFuture.runAsync(this::otherWritesTheNode)
                .join();
        assertThrows(ConcurrentUpdateException.class, () -> rename(since, runs, writes));
        assertEquals(2, runs.get());
        assertEquals("Ada!!", load().name);
    }

    @Test
    void aTransactionThatOnlyChecksAndADeleteInOne() {
        db.runTxn(tx -> {
            tx.save(tx.get(at), etag);
        });
        otherWritesTheNode();
        assertThrows(
                ConcurrentUpdateException.class,
                () -> db.runTxn(tx -> {
                    tx.save(tx.get(at), etag);
                }));
        assertThrows(
                ConcurrentUpdateException.class,
                () -> db.runTxn(tx -> {
                    tx.delete(at, etag);
                }));
        Version now = load().version;
        db.runTxn(tx -> {
            tx.delete(at, now);
        });
    }

    @Test
    void theSameKeyAgainIsAlreadyCommitted() {
        var runs = new AtomicInteger();
        var key = TxnOptions.key(id);
        db.runTxn(key, tx -> {
            runs.incrementAndGet();
            Member m = tx.get(at);
            m.name = "Grace";
            tx.save(m, etag);
        });
        assertThrows(
                AlreadyCommittedException.class,
                () -> db.runTxn(key, tx -> {
                    runs.incrementAndGet();
                }));
        assertEquals(1, runs.get());
    }

    @Test
    void twoSavesOfOneObjectInOneTransaction() {
        assertThrows(
                DuplicateWriteException.class,
                () -> db.runTxn(tx -> {
                    Member m = tx.get(at);
                    m.name = "Grace";
                    tx.save(m, etag);
                    tx.save(m, etag);
                }));
        assertEquals("Ada", load().name);
    }
}
