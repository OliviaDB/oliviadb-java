// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.DecodeException;
import com.oliviadb.client.model.AlreadyCommittedException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Outcome;
import com.oliviadb.client.model.Receipt;
import com.oliviadb.client.model.StaleEntityException;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.SchemaEmitter;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * A committed write whose returned node cannot be read (an enum value the class does not know, a
 * constructor that throws) is not a failure of the write: a caller who repeats would do it twice.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CommittedUnreadableLiveTest {
    /** The class of an application that knows every state, and whose schema the server has. */
    static final class Newer {
        enum State {
            ACTIVE,
            DORMANT
        }

        record Note(String text) {}

        @Aggregate
        static class Ledger {
            @Key(type = "string(36)")
            String id;

            @Field(number = 1, type = "decimal(12,2)")
            BigDecimal balance;

            @Field(number = 2)
            State state;

            @Field(number = 3, type = "string(40)")
            Note note;

            Ledger() {}

            Ledger(String id, State state) {
                this.id = id;
                this.balance = new BigDecimal("100.00");
                this.state = state;
                this.note = new Note("fine");
            }
        }
    }

    /** An older build of the application: no {@code DORMANT}, and a value type that refuses some texts. */
    static final class Older {
        static volatile boolean refuse;

        enum State {
            ACTIVE
        }

        record Note(String text) {
            Note {
                if (refuse && text.startsWith("boom")) {
                    throw new IllegalStateException("the constructor refuses " + text);
                }
            }
        }

        @Aggregate
        static class Ledger {
            @Key(type = "string(36)")
            String id;

            @Field(number = 1, type = "decimal(12,2)")
            BigDecimal balance;

            @Field(number = 2)
            State state;

            @Field(number = 3, type = "string(40)")
            Note note;

            Ledger() {}
        }
    }

    @TempDir
    static Path dir;

    ModelServer server;
    OliviaDbClient client;
    NativePool pool;
    EntityDb newer;
    /** The older build over HTTP, and over the native protocol where the test server has it. */
    final List<EntityDb> older = new ArrayList<>();

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, SchemaEmitter.emit("ledger", 1, Newer.Ledger.class) + """

                profile app for service "app" {
                  consistency strong
                  idempotency keep 1d
                  txn scope cross max 16 records
                  get    Ledger/{id}
                  insert Ledger
                  update Ledger/{id}
                }
                """);
        client = server.client(ModelServer.KEY);
        newer = EntityDb.open(client, "ledger", 1, Newer.Ledger.class);
        older.add(EntityDb.open(client, "ledger", 1, Older.Ledger.class));
        if (server.ca != null) {
            pool = NativePool.tls(
                    List.of(server.nativeHost + ":" + server.nativePort),
                    new NativeClient.TlsOptions().caFile(server.ca),
                    "token",
                    ModelServer.KEY,
                    2);
            older.add(EntityDb.open(pool, "ledger", 1, Older.Ledger.class));
        }
    }

    @AfterAll
    void stop() throws Exception {
        if (server != null) {
            if (pool != null) {
                pool.close();
            }
            client.close();
            server.close();
        }
    }

    private String account(Newer.State state) {
        String id = UUID.randomUUID().toString();
        newer.insert(new Newer.Ledger(id, state));
        return id;
    }

    private BigDecimal balance(String id) {
        return newer.repository(Newer.Ledger.class).get(newer.ref(Newer.Ledger.class, id)).balance;
    }

    private static void says(Receipt<?> receipt) {
        DecodeException e = assertThrows(DecodeException.class, receipt::value);
        assertTrue(
                e.getMessage()
                        .startsWith("the change is committed at version " + receipt.version()
                                + " and must not be repeated; its returned value cannot be read: "),
                e.getMessage());
        assertTrue(e.getCause() != null, "the decode error is the cause");
    }

    @Test
    void aTransactionThatCommittedReturnsAndEveryReceiptIsFilled() {
        for (EntityDb db : older) {
            String dormant = account(Newer.State.DORMANT);
            String active = account(Newer.State.ACTIVE);
            var first = db.ref(Older.Ledger.class, dormant);
            var second = db.ref(Older.Ledger.class, active);
            List<Receipt<Older.Ledger>> receipts = db.runTxn(tx -> {
                return List.of(
                        tx.increment(
                                first, CommittedUnreadableLiveTest_Older_Ledger_.BALANCE, new BigDecimal("-30.00")),
                        tx.increment(
                                second, CommittedUnreadableLiveTest_Older_Ledger_.BALANCE, new BigDecimal("30.00")));
            });
            assertEquals(new BigDecimal("70.00"), balance(dormant));
            assertEquals(new BigDecimal("130.00"), balance(active));
            for (var r : receipts) {
                assertEquals(Outcome.UPDATED, r.outcome());
                assertEquals(receipts.get(0).version(), r.version());
            }
            says(receipts.get(0));
            assertTrue(receipts.get(1).value().isPresent());
        }
    }

    @Test
    void aRepeatUnderTheCallersKeyAnswersAsForAReadableOne() {
        for (EntityDb db : older) {
            String id = account(Newer.State.DORMANT);
            var at = db.ref(Older.Ledger.class, id);
            String key = UUID.randomUUID().toString();
            db.runTxn(TxnOptions.key(key), tx -> {
                tx.increment(at, CommittedUnreadableLiveTest_Older_Ledger_.BALANCE, new BigDecimal("-30.00"));
            });
            var again = assertThrows(
                    AlreadyCommittedException.class,
                    () -> db.runTxn(TxnOptions.key(key), tx -> {
                        tx.increment(at, CommittedUnreadableLiveTest_Older_Ledger_.BALANCE, new BigDecimal("-30.00"));
                    }));
            says(again.result().receipts().get(0));
            says(db.txnResult(key).orElseThrow().receipts().get(0));
            assertEquals(new BigDecimal("70.00"), balance(id));
        }
    }

    @Test
    void aSaveOutsideATransactionReturnsAndTheObjectIsStale() {
        for (EntityDb db : older) {
            Older.refuse = false;
            String id = account(Newer.State.ACTIVE);
            Older.Ledger loaded = db.repository(Older.Ledger.class).get(db.ref(Older.Ledger.class, id));
            loaded.note = new Older.Note("boom now");
            loaded.balance = new BigDecimal("70.00");
            Older.refuse = true;
            try {
                Receipt<Older.Ledger> receipt = db.save(loaded);
                assertEquals(Outcome.UPDATED, receipt.outcome());
                says(receipt);
                assertThrows(StaleEntityException.class, () -> db.save(loaded));
                assertEquals(new BigDecimal("70.00"), balance(id));
                // Reads are unchanged.
                assertThrows(
                        DecodeException.class,
                        () -> db.repository(Older.Ledger.class).get(db.ref(Older.Ledger.class, id)));
            } finally {
                Older.refuse = false;
            }
        }
    }
}
