// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.model.Address;
import com.oliviadb.client.model.AlreadyCommittedException;
import com.oliviadb.client.model.ConcurrentUpdateException;
import com.oliviadb.client.model.DuplicateWriteException;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.InvalidCursorException;
import com.oliviadb.client.model.Listing;
import com.oliviadb.client.model.NotLoadedException;
import com.oliviadb.client.model.Outcome;
import com.oliviadb.client.model.OutcomeUnknownException;
import com.oliviadb.client.model.Page;
import com.oliviadb.client.model.ReadAfterWriteException;
import com.oliviadb.client.model.Receipt;
import com.oliviadb.client.model.Ref;
import com.oliviadb.client.model.Repository;
import com.oliviadb.client.model.StaleEntityException;
import com.oliviadb.client.model.TxnOptions;
import com.oliviadb.client.model.TxnResult;
import com.oliviadb.client.v2.Cursor;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** The model against a server: what spec sdk-model.md says of each operation. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelLiveTest {
    @TempDir
    static Path dir;

    ModelServer server;
    OliviaDbClient client;
    /** Over the transport under test. */
    EntityDb db;

    private LossyTransport lossy;
    private EntityDb lossyDb;

    /** The handle the tests use, but the lost answers'. */
    EntityDb open() throws Exception {
        return Bank.open(client);
    }

    @BeforeAll
    void start() throws Exception {
        server = ModelServer.start(dir, Bank.schema());
        client = server.client(ModelServer.KEY);
        db = open();
        lossy = new LossyTransport(client);
        lossyDb = Bank.open(lossy);
    }

    @AfterAll
    void stop() throws Exception {
        if (server != null) {
            client.close();
            server.close();
        }
    }

    private static String id() {
        return UUID.randomUUID().toString().substring(0, 18);
    }

    private Address<Account> account(String balance) {
        String id = id();
        db.insert(new Account(id, balance, "current"));
        return db.ref(Account.class, id);
    }

    private Account read(Address<Account> a) {
        return db.repository(Account.class).get(a);
    }

    private BigDecimal balance(Address<Account> a) {
        return read(a).balance.amount();
    }

    // ---- reading and writing ----

    @Test
    void anEntityIsBuiltFromItsNodeAndASaveRefreshesIt() {
        String id = id();
        Account a = new Account(id, "10.00", "current");
        Receipt<Account> inserted = db.insert(a);
        assertEquals(Outcome.INSERTED, inserted.outcome());
        assertSame(a, inserted.value().orElseThrow());
        assertEquals(inserted.version(), a.version);

        a.title = "savings";
        Receipt<Account> saved = db.save(a);
        assertEquals(Outcome.UPDATED, saved.outcome());
        assertEquals(saved.version(), a.version);
        assertNotEquals(inserted.version(), a.version);
        a.title = "third";
        db.save(a);
        assertEquals("third", read(db.ref(Account.class, id)).title);
    }

    @Test
    void valueTypesCodesOptionalsDatesAndReferencesGoThereAndBack() {
        String boss = id();
        db.insert(Person.of(boss, "Kyiv", 1));
        String id = id();
        Person p = new Person(
                id,
                id + "@example.com",
                "Lviv",
                2,
                Status.CLOSED,
                Optional.of("x"),
                LocalDate.of(1990, 2, 3),
                Optional.of(Ref.of(db.ref(Person.class, boss))));
        db.insert(p);
        Repository<Person> people = db.repository(Person.class);
        Person got = people.get(db.ref(Person.class, id));
        assertEquals(p, got);
        assertEquals(boss, people.get(got.referrer().orElseThrow()).id());
        assertEquals(
                "CLOSED",
                client.request("GET", "/v1/aggregates/Person/" + id, null)
                        .path("fields")
                        .path("status")
                        .asText());

        // Records change by two values; the old one is stale, the receipt has the new one.
        Person after =
                new Person(id, got.email(), "Odesa", 2, got.status(), Optional.empty(), got.born(), got.referrer());
        Person fresh = db.update(got, after).value().orElseThrow();
        assertEquals("Odesa", fresh.city());
        assertEquals(Optional.empty(), fresh.note());
        assertThrows(StaleEntityException.class, () -> db.update(got, after));
        db.update(fresh, Person.of(id, "Dnipro", 3));
        assertEquals("Dnipro", people.get(db.ref(Person.class, id)).city());
        assertThrows(IllegalArgumentException.class, () -> db.save(people.get(db.ref(Person.class, id))));

        PersonCity view = db.repository(PersonCity.class).get(db.ref(PersonCity.class, id));
        assertEquals(new PersonCity(id, "Dnipro"), view);
        assertThrows(IllegalArgumentException.class, () -> db.insert(new PersonCity(id(), "x")));
    }

    @Test
    void aMissingNodeAndATakenEmailAreTheDeclaredExceptions() {
        Repository<Person> people = db.repository(Person.class);
        String id = id();
        assertEquals(Optional.empty(), people.find(db.ref(Person.class, id)));
        assertThrows(Person.Missing.class, () -> people.get(db.ref(Person.class, id)));
        assertThrows(Person.Missing.class, () -> people.getAll(List.of(db.ref(Person.class, id))));
        db.insert(Person.of(id, "Kyiv", 1));
        assertThrows(OliviaDbException.DuplicateKeyException.class, () -> db.insert(Person.of(id, "Kyiv", 1)));
        String other = id();
        Person twin = new Person(
                other, id + "@example.com", "Kyiv", 1, Status.ACTIVE, Optional.empty(), null, Optional.empty());
        var taken = assertThrows(Person.EmailTaken.class, () -> db.insert(twin));
        assertEquals("person_by_email", taken.refusal.index());
        assertEquals(db.ref(Person.class, other), taken.refusal.address());
    }

    @Test
    void conditionsAreRefusedByTheirDeclarationOrTheCallsException() {
        Address<Account> a = account("10.00");
        var broke = assertThrows(
                Account.InsufficientFunds.class,
                () -> db.transaction(tx -> {
                    tx.increment(a, Account_.BALANCE, Money.of("-11.00"));
                    tx.require(a, Account_.FUNDS);
                }));
        assertEquals("funds", broke.refusal.condition());
        assertThrows(
                Account.InsufficientFunds.class,
                () -> db.transaction(tx -> {
                    tx.check(a, Account_.BALANCE.ge(Money.of("11.00")), Account.InsufficientFunds.class);
                    tx.set(a, Account_.TITLE, "never");
                }));
        assertThrows(
                OliviaDbException.PreconditionFailedException.class,
                () -> db.transaction(tx -> {
                    tx.check(a, Account_.BALANCE.ge(Money.of("11.00")).or(Account_.TITLE.eq("no")));
                }));
        assertEquals("current", read(a).title);
        assertEquals(new BigDecimal("10.00"), balance(a));
    }

    @Test
    void aConditionOnTheResultIsJudgedAfterAllWritesWhereverItWasCalled() {
        Address<Account> a = account("10.00");
        assertThrows(
                Account.InsufficientFunds.class,
                () -> db.transaction(tx -> {
                    tx.require(a, Account_.FUNDS);
                    tx.increment(a, Account_.BALANCE, Money.of("-11.00"));
                }));
        assertEquals(new BigDecimal("10.00"), balance(a));
    }

    @Test
    void aHeldTransactionTakesTheHandlesWritesAndTheRepositoriesReads() throws Exception {
        Address<Account> a = account("10.00");
        EntityDb own = open();
        var held = new com.oliviadb.client.model.Tx[1];
        own.joining(() -> Optional.ofNullable(held[0]));
        Address<Account> mine = own.ref(Account.class, a.toString().substring("Account/".length()));
        Repository<Account> accounts = own.repository(Account.class);

        held[0] = own.begin();
        Account x = accounts.get(mine);
        x.title = "held";
        Receipt<Account> saved = own.save(x);
        assertThrows(NotLoadedException.class, saved::version);
        assertEquals("current", read(a).title);
        assertThrows(ReadAfterWriteException.class, () -> accounts.find(mine));
        assertThrows(IllegalStateException.class, () -> accounts.list());
        held[0].commit();
        assertThrows(IllegalStateException.class, held[0]::rollback);
        assertEquals("held", read(a).title);
        assertEquals(Outcome.UPDATED, saved.outcome());

        // What the transaction read is what its commit depends on.
        held[0] = own.begin();
        Account y = accounts.get(mine);
        db.transaction(tx -> {
            tx.increment(a, Account_.MOVES, 1L);
        });
        y.title = "late";
        own.save(y);
        assertThrows(ConcurrentUpdateException.class, held[0]::commit);
        assertEquals("held", read(a).title);

        held[0] = own.begin();
        Account z = accounts.get(mine);
        z.title = "rolled back";
        own.save(z);
        held[0].rollback();
        held[0] = null;
        assertThrows(StaleEntityException.class, () -> own.save(z));
        assertEquals("held", read(a).title);
        assertThrows(
                IllegalStateException.class,
                () -> own.transaction(tx -> {
                    tx.commit();
                }));
    }

    @Test
    void aKeyWithSeparatorsNamesOneNode() {
        String id = "a b,c/d%e:f~" + id().substring(0, 6);
        db.insert(new Account(id, "1.00", "odd key"));
        Address<Account> a = db.ref(Account.class, id);
        db.insertUnder(a, new Entry(1, "one"));
        assertEquals(id, read(a).id);
        assertEquals(1, db.repository(Entry.class).list(a).stream().count());
        Account x = db.repository(Account.class).get(a, Account_.ENTRIES);
        x.title = "saved";
        db.save(x);
        db.transaction(tx -> {
            Account y = tx.get(a);
            assertEquals("saved", y.title);
            tx.increment(y, Account_.MOVES, 1L);
        });
        assertEquals(1, read(a).moves);
        db.delete(a);
        assertEquals(Optional.empty(), db.repository(Account.class).find(a));
    }

    @Test
    void deletingAnEntityIsGuardedAndDeletingAnAddressIsNot() {
        Address<Account> a = account("1.00");
        Account first = read(a);
        Account second = read(a);
        second.title = "changed";
        db.save(second);
        assertThrows(ConcurrentUpdateException.class, () -> db.delete(first));
        assertEquals(Outcome.DELETED, db.delete(read(a)).outcome());
        Address<Account> b = account("1.00");
        db.delete(b);
        assertEquals(Optional.empty(), db.repository(Account.class).find(b));
        assertThrows(StaleEntityException.class, () -> db.save(new Account(id(), "1.00", "never read")));
    }

    // ---- concurrent writers ----

    @Test
    void theSecondOfTwoWritersIsRefusedAndByFieldOnlyOfTheSameField() {
        Address<Account> a = account("10.00");
        Account one = read(a);
        Account two = read(a);
        one.balance = Money.of("9.00");
        two.title = "two";
        db.save(one);
        assertThrows(ConcurrentUpdateException.class, () -> db.save(two));
        assertEquals("current", read(a).title);

        Account three = read(a);
        Account four = read(a);
        three.balance = Money.of("8.00");
        four.title = "four";
        db.save(three);
        db.saveByField(four);
        assertEquals("four", read(a).title);
        assertEquals(new BigDecimal("8.00"), balance(a));

        Account five = read(a);
        Account six = read(a);
        five.balance = Money.of("7.00");
        six.balance = Money.of("6.00");
        db.save(five);
        assertThrows(ConcurrentUpdateException.class, () -> db.saveByField(six));
    }

    @Test
    void twoWithdrawalsOfSixtyFromAHundredGiveOne() throws Exception {
        Address<Account> a = account("100.00");
        var both = new java.util.concurrent.CyclicBarrier(2);
        AtomicInteger runs = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> done = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                done.add(pool.submit(() -> {
                    boolean[] first = {true};
                    return db.runTxn(tx -> {
                        runs.incrementAndGet();
                        Account x = tx.get(a);
                        if (first[0]) {
                            first[0] = false;
                            await(both);
                        }
                        if (x.balance.amount().compareTo(new BigDecimal("60")) < 0) {
                            return false;
                        }
                        x.balance = new Money(x.balance.amount().subtract(new BigDecimal("60")));
                        tx.save(x);
                        return true;
                    });
                }));
            }
            int withdrawn = 0;
            for (Future<Boolean> f : done) {
                withdrawn += f.get() ? 1 : 0;
            }
            assertEquals(1, withdrawn);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(new BigDecimal("40.00"), balance(a));
        assertEquals(3, runs.get());
    }

    private static void await(java.util.concurrent.CyclicBarrier b) {
        try {
            b.await(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void manyWritersOfOneRecordLoseNoUpdate() throws Exception {
        Address<Account> a = account("0.00");
        AtomicInteger applied = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                done.add(pool.submit(() -> {
                    try {
                        db.runTxn(tx -> {
                            Account x = tx.get(a);
                            x.moves++;
                            tx.save(x);
                        });
                        applied.incrementAndGet();
                    } catch (ConcurrentUpdateException lost) {
                        // four runs were not enough: nothing of it was written
                    }
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(applied.get() > 0);
        assertEquals(applied.get(), read(a).moves);
    }

    // ---- transactions ----

    @Test
    void aChangedReadRunsTheWorkAgainAndTheRefusedRunsObjectsAreStale() {
        Address<Account> a = account("10.00");
        List<Account> seen = new ArrayList<>();
        Receipt<?>[] receipt = new Receipt<?>[1];
        db.runTxn(tx -> {
            Account x = tx.get(a);
            seen.add(x);
            if (seen.size() == 1) {
                db.transaction(other -> {
                    other.increment(a, Account_.MOVES, 1L);
                });
            }
            x.title = "mine";
            receipt[0] = tx.save(x);
            assertThrows(NotLoadedException.class, receipt[0]::version);
        });
        assertEquals(2, seen.size());
        assertThrows(StaleEntityException.class, () -> db.save(seen.get(0)));
        assertEquals(Outcome.UPDATED, receipt[0].outcome());
        assertEquals("mine", seen.get(1).title);
        assertEquals(1, seen.get(1).moves);
        seen.get(1).title = "after the commit";
        db.save(seen.get(1));
    }

    @Test
    void aRecordThatWasNotThereGuardsAndSoDoesAnyReadOfAChangedOne() {
        String id = id();
        Address<Account> a = db.ref(Account.class, id);
        Address<Account> log = account("0.00");
        AtomicInteger runs = new AtomicInteger();
        String found = db.runTxn(tx -> {
            Optional<Account> x = tx.find(a);
            if (runs.incrementAndGet() == 1) {
                db.insert(new Account(id, "5.00", "meanwhile"));
            }
            tx.set(log, Account_.TITLE, x.isPresent() ? "was there" : "was not");
            return x.map(y -> y.title).orElse("none");
        });
        assertEquals("meanwhile", found);
        assertEquals(2, runs.get());
        assertEquals("was there", read(log).title);
    }

    @Test
    void aFetchAndAListOfChildrenDependOnWhatIsNotThereYet() {
        Address<Account> a = account("10.00");
        db.insertUnder(a, new Entry(1, "one"));
        for (boolean fetch : new boolean[] {true, false}) {
            AtomicInteger runs = new AtomicInteger();
            int counted = db.runTxn(tx -> {
                int n = 0;
                if (fetch) {
                    for (Entry e : tx.get(a, Account_.ENTRIES).entries) {
                        n++;
                    }
                } else {
                    for (Entry e : tx.list(Entry.class, a)) {
                        n++;
                    }
                }
                if (runs.incrementAndGet() == 1) {
                    db.insertUnder(a, new Entry(fetch ? 2 : 3, "meanwhile"));
                }
                tx.set(a, Account_.TITLE, "counted " + n);
                return n;
            });
            assertEquals(2, runs.get());
            assertEquals(fetch ? 2 : 3, counted);
        }
    }

    @Test
    void peekDependsOnNothingButGuardsWhatItSaves() {
        Address<Account> a = account("10.00");
        Address<Account> other = account("1.00");
        AtomicInteger runs = new AtomicInteger();
        db.runTxn(tx -> {
            tx.peek(a);
            if (runs.incrementAndGet() == 1) {
                db.transaction(t -> {
                    t.increment(a, Account_.MOVES, 1L);
                });
            }
            tx.set(other, Account_.TITLE, "x");
        });
        assertEquals(1, runs.get());
        runs.set(0);
        db.runTxn(tx -> {
            Account x = tx.peek(a);
            if (runs.incrementAndGet() == 1) {
                db.transaction(t -> {
                    t.increment(a, Account_.MOVES, 1L);
                });
            }
            x.title = "saved";
            tx.save(x);
        });
        assertEquals(2, runs.get());
    }

    @Test
    void orderingRulesOfATransaction() {
        Address<Account> a = account("10.00");
        assertThrows(
                ReadAfterWriteException.class,
                () -> db.transaction(tx -> {
                    tx.set(a, Account_.TITLE, "x");
                    tx.get(a);
                }));
        assertThrows(
                DuplicateWriteException.class,
                () -> db.transaction(tx -> {
                    Account x = tx.get(a);
                    x.title = "y";
                    tx.save(x);
                    tx.save(x);
                }));
        Account outside = read(a);
        assertThrows(
                StaleEntityException.class,
                () -> db.transaction(tx -> {
                    tx.delete(outside);
                }));
        java.util.function.Consumer<com.oliviadb.client.model.Tx> fails = tx -> {
            tx.set(a, Account_.TITLE, "thrown away");
            throw new ArithmeticException();
        };
        assertThrows(ArithmeticException.class, () -> db.transaction(fails));
        assertEquals("current", read(a).title);
    }

    // ---- lost answers ----

    @Test
    void aLostAnswerIsNotAppliedTwice() {
        Address<Account> a = account("0.00");
        lossy.writes.clear();
        lossy.lose.set(1);
        var receipt = lossyDb.transaction(tx -> {
            return tx.increment(lossyDb.ref(Account.class, a.toString().split("/")[1]), Account_.MOVES, 1L);
        });
        assertTrue(receipt.replayed());
        assertEquals(1, read(a).moves);
        assertEquals(2, lossy.writes.size());
        assertEquals(lossy.writes.get(0), lossy.writes.get(1));

        // A single insert goes by its route, under the same key.
        String id = id();
        lossy.lose.set(1);
        lossyDb.insert(new Account(id, "1.00", "once"));
        assertEquals("once", read(db.ref(Account.class, id)).title);
    }

    @Test
    void fourLostAnswersLeaveAKeyThatTellsTheResult() {
        String id = id();
        db.insert(new Account(id, "0.00", "current"));
        Account x = lossyDb.repository(Account.class).get(lossyDb.ref(Account.class, id));
        x.title = "new";
        lossy.writes.clear();
        lossy.lose.set(4);
        var unknown = assertThrows(OutcomeUnknownException.class, () -> lossyDb.save(x));
        assertEquals(4, lossy.writes.size());
        assertEquals(1, new java.util.HashSet<>(lossy.writes).size());
        assertThrows(StaleEntityException.class, () -> lossyDb.save(x));
        TxnResult result = lossyDb.txnResult(unknown.key().orElseThrow()).orElseThrow();
        // The guard of the save is stored with the result and has no receipt (sdk-model.md 5.5).
        assertEquals(1, result.receipts().size());
        assertEquals(Outcome.UPDATED, result.receipts().get(0).outcome());
        assertTrue(result.receipts().get(0).replayed());
        assertEquals("new", ((Account) result.receipts().get(0).value().orElseThrow()).title);
    }

    @Test
    void aStoredResultHasReceiptsOfTheWritesOnly() throws Exception {
        Address<Account> a = account("10.00");
        Address<Account> b = account("10.00");
        String key = UUID.randomUUID().toString();
        db.runTxn(TxnOptions.key(key), tx -> {
            tx.get(b); // guarded: the node is read and not written
            tx.check(a, Account_.BALANCE.ge(Money.of("1.00")));
            tx.require(a, Account_.FUNDS);
            tx.increment(a, Account_.MOVES, 1L);
        });
        var receipts = db.txnResult(key).orElseThrow().receipts();
        // The increment and the require (an update of its node, sent after the writes); no guard, no check.
        assertEquals(
                List.of(Outcome.UPDATED, Outcome.UPDATED),
                receipts.stream().map(Receipt::outcome).toList());
        assertEquals(a, receipts.get(0).address());
        assertEquals(a, receipts.get(1).address());
        assertEquals(1, ((Account) receipts.get(0).value().orElseThrow()).moves);
    }

    @Test
    void theApplicationsKeyRunsTheWorkOnce() {
        Address<Account> a = account("0.00");
        String key = "order-" + id();
        AtomicInteger runs = new AtomicInteger();
        java.util.function.Consumer<com.oliviadb.client.model.Tx> work = tx -> {
            runs.incrementAndGet();
            tx.increment(a, Account_.MOVES, 1L);
        };
        assertEquals(Optional.empty(), db.txnResult(key));
        db.runTxn(TxnOptions.key(key), work);
        var done = assertThrows(AlreadyCommittedException.class, () -> db.runTxn(TxnOptions.key(key), work));
        assertEquals(1, runs.get());
        assertEquals(1, read(a).moves);
        assertEquals(a, done.result().receipts().get(0).address());
    }

    // ---- listings ----

    @Test
    void listingsPageBoundFilterAndReverse() {
        Address<Account> a = account("10.00");
        for (int i = 1; i <= 7; i++) {
            db.insertUnder(a, new Entry(i, i % 2 == 0 ? "even" : "odd"));
        }
        var entries = db.repository(Entry.class).list(a);
        Page<Entry> page = entries.limit(3).page();
        assertEquals(List.of(1, 2, 3), page.items().stream().map(Entry::seq).toList());
        assertTrue(page.hasMore());
        assertEquals(
                List.of(4, 5, 6),
                entries.limit(3).after(page.cursor()).page().items().stream()
                        .map(Entry::seq)
                        .toList());
        assertEquals(
                List.of(7, 6),
                entries.descending().limit(2).page().items().stream()
                        .map(Entry::seq)
                        .toList());
        assertEquals(
                List.of(3, 5),
                entries.limit(1).from(2).to(5).where(Entry_.TEXT.eq("odd")).stream()
                        .map(Entry::seq)
                        .toList());
        assertEquals(7, entries.limit(2).stream().count());
    }

    @Test
    void aCursorIsOfItsListingAndOfNothingElse() {
        Address<Account> a = account("10.00");
        Address<Account> b = account("10.00");
        for (int i = 1; i <= 5; i++) {
            db.insertUnder(a, new Entry(i, "e"));
            db.insertUnder(b, new Entry(i, "e"));
        }
        var entries = db.repository(Entry.class).list(a);
        var cursor = entries.limit(2).page().cursor();
        assertEquals(
                List.of(3, 4),
                db.repository(Entry.class).list(a).after(new Cursor(cursor.text())).limit(2).page().items().stream()
                        .map(Entry::seq)
                        .toList());
        refused(db.repository(Entry.class).list(b), cursor);
        refused(entries.descending(), cursor);
        refused(entries.from(2), cursor);
        refused(entries.to(4), cursor);
        refused(entries.where(Entry_.TEXT.eq("e")), cursor);

        String city = "C" + id();
        String other = "C" + id();
        for (int rank = 1; rank <= 4; rank++) {
            db.insert(Person.of(city + rank, city, rank));
            db.insert(Person.of(other + rank, other, rank));
        }
        Repository<Person> people = db.repository(Person.class);
        var ranks = people.listBy(Person_.CITY, city).limit(2);
        var ofCity = ranks.page().cursor();
        assertEquals(
                List.of(3, 4),
                ranks.after(ofCity).page().items().stream().map(Person::rank).toList());
        refused(people.listBy(Person_.CITY, other), ofCity);
        refused(people.list(), ofCity);
        refused(entries, ofCity);
        refused(ranks, cursor);
        var all = people.list().limit(2).page().cursor();
        refused(ranks, all);

        for (var listing : List.of(entries, entries.limit(1))) {
            String text = cursor.text();
            for (int i = 0; i < text.length(); i++) {
                refused(listing, new Cursor(text.substring(0, i)));
                char c = text.charAt(i);
                refused(listing, new Cursor(text.substring(0, i) + (c == 'a' ? 'b' : 'a') + text.substring(i + 1)));
            }
            refused(listing, new Cursor(text + "a"));
            refused(listing, new Cursor("1:00"));
            refused(listing, new Cursor("made up"));
            refused(listing, new Cursor("ol1.WyIiLCIiXQ.0000000000000000"));
        }
    }

    private static void refused(Listing<?> listing, Cursor cursor) {
        assertThrows(InvalidCursorException.class, () -> listing.after(cursor).page(), cursor.text());
    }

    @Test
    void aFetchThatIsCutGoesOnAtTheSameVersion() {
        Address<Account> a = account("10.00");
        List<com.oliviadb.client.model.Receipt<Entry>> many = new ArrayList<>();
        for (int i = 1; i <= 205; i++) {
            many.add(db.insertUnder(a, new Entry(i, "e")));
        }
        Account x = db.repository(Account.class).get(a, Account_.ENTRIES);
        db.insertUnder(a, new Entry(206, "later"));
        assertEquals(205, x.entries.stream().count());
        assertThrows(NotLoadedException.class, () -> read(a).entries.iterator());
    }

    @Test
    void withoutAsOfAllowedTheLaterPagesReadTheDataAsTheyAre() {
        Address<Account> a = account("10.00");
        for (int i = 1; i <= 3; i++) {
            db.insertUnder(a, new Entry(i, "e"));
        }
        var plain = server.client(ModelServer.PLAIN_KEY);
        try {
            EntityDb other = Bank.open(plain);
            var entries = other.repository(Entry.class)
                    .list(other.ref(Account.class, a.toString().substring("Account/".length())))
                    .limit(2);
            Page<Entry> first = entries.page();
            db.insertUnder(a, new Entry(4, "later"));
            Page<Entry> second = entries.after(first.cursor()).page();
            assertFalse(second.oneState());
            assertEquals(List.of(3, 4), second.items().stream().map(Entry::seq).toList());
            assertThrows(
                    OliviaDbException.ForbiddenException.class,
                    () -> entries.after(first.cursor())
                            .snapshot(com.oliviadb.client.Snapshot.REQUIRED)
                            .page());
        } finally {
            plain.close();
        }
    }

    @Test
    void indexesFindOneAndListMany() {
        String city = "C" + id();
        for (int rank = 1; rank <= 5; rank++) {
            db.insert(Person.of(city + rank, city, rank));
        }
        Repository<Person> people = db.repository(Person.class);
        assertEquals(
                3,
                people.findBy(Person_.EMAIL, city + "3@example.com")
                        .orElseThrow()
                        .rank());
        assertEquals(Optional.empty(), people.findBy(Person_.EMAIL, "nobody@example.com"));
        assertEquals(
                List.of(2, 3, 4),
                people.listBy(Person_.CITY, city).from(2).to(4).limit(2).stream()
                        .map(Person::rank)
                        .toList());
        assertEquals(
                List.of(5),
                people.listBy(List.of(Person_.CITY, Person_.RANK), List.of(city, 5)).stream()
                        .map(Person::rank)
                        .toList());
        // No value for the last part: from and to bound it, or nothing does.
        assertEquals(
                List.of(2, 3, 4),
                people.listBy(List.of(Person_.CITY, Person_.RANK), List.of(city)).from(2).to(4).limit(2).stream()
                        .map(Person::rank)
                        .toList());
        assertEquals(
                List.of(1, 2, 3, 4, 5),
                people.listBy(Person_.CITY).stream()
                        .filter(p -> p.city().equals(city))
                        .map(Person::rank)
                        .toList());
        db.transaction(tx -> {
            assertTrue(tx.findByUnguarded(Person.class, Person_.EMAIL, city + "1@example.com")
                    .isPresent());
            assertFalse(tx.listByUnguarded(Person.class, Person_.CITY, city)
                    .limit(1)
                    .page()
                    .items()
                    .isEmpty());
            assertTrue(tx.listUnguarded(Person.class).limit(1).page().hasMore());
        });
    }

    @Test
    void moreThanAHundredAddressesAreSeveralRequests() {
        List<Address<Account>> all = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            all.add(account("1.00"));
        }
        assertEquals(101, db.repository(Account.class).getAll(all).size());
        int got = db.transaction(tx -> {
            return tx.getAll(all).size();
        });
        assertEquals(101, got);
    }
}
