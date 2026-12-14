// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.gen.sdk.sdk.Book;
import com.oliviadb.gen.sdk.sdk.SdkDb;
import com.oliviadb.gen.sdk.sdk.Shelf;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.OliviaDbClientHealthIndicator;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.ConcurrencyFailureException;

/**
 * The starter's typed client against the test server (tools/test-server.sh, schema tools/sdk.olv,
 * profile sdk: "txn scope cross", "as_of allowed"): the generated Db as a bean, {@code
 * @Transactional} all or nothing with a precondition (spec {@code sdk-dsl.md}, transactions;
 * {@code unchanged} answered 412), a write in a read-only transaction refused, {@code @AsOf}
 * reads, an aggregate repository, health and metrics. Run over the native protocol and over HTTP
 * by the two subclasses.
 */
abstract class ClientTests {
    private static final AtomicInteger N = new AtomicInteger();

    @Autowired
    ClientApp.Library library;

    @Autowired
    ClientApp.Shelves shelves;

    @Autowired
    AggregateTemplate<?> aggregates;

    @Autowired
    Db db;

    @Autowired
    MeterRegistry meters;

    @Autowired
    OliviaDbClientHealthIndicator health;

    /** A shelf id no other test uses (string(16)). */
    static String id() {
        return "s" + Long.toString(System.currentTimeMillis() % 100_000_000L, 36) + "-" + N.incrementAndGet();
    }

    @Test
    void theDbIsTheGeneratedOne() {
        assertInstanceOf(SdkDb.class, db);
        assertInstanceOf(SdkDb.class, library.db());
    }

    @Test
    void transactionsAreAllOrNothing() {
        String a = id();
        String b = id();
        assertThrows(IllegalStateException.class, () -> library.addAll(List.of(a, b), true));
        assertFalse(shelves.existsById(a), "rolled back: nothing was sent");
        assertFalse(shelves.existsById(b));
        library.addAll(List.of(a, b), false);
        assertEquals("label " + a, shelves.findById(a).orElseThrow().label());
        assertEquals("label " + b, shelves.findById(b).orElseThrow().label());
    }

    @Test
    void aFailedPreconditionIsAConcurrencyFailure() {
        String a = id();
        shelves.insert(new Shelf.New(a, "first", 0));
        long v = aggregates.getVersioned(Shelf.key(a)).version();
        shelves.relabel(a, "changed"); // outside a transaction: sent at once
        assertThrows(ConcurrencyFailureException.class, () -> library.relabelIfUnchanged(a, "late", v));
        assertEquals("changed", shelves.findById(a).orElseThrow().label(), "the transaction wrote nothing");
        long now = aggregates.getVersioned(Shelf.key(a)).version();
        library.relabelIfUnchanged(a, "on time", now);
        assertEquals("on time", shelves.findById(a).orElseThrow().label());
        Timer t = meters.find("oliviadb.client.requests")
                .tag("operation", "txn")
                .tag("outcome", "412")
                .timer();
        assertTrue(t != null && t.count() >= 1, "the 412 is measured");
        // The same request as a Micrometer observation (OliviaDB/oliviadb#111).
        assertTrue(ClientApp.OBSERVED.contains("oliviadb.client.request:txn:412"), "observed: " + ClientApp.OBSERVED);
    }

    @Test
    void aChildReadInATreeKnowsItsPathAndCanBeDeletedByIt() {
        // Issue 32: the answer names every node's path; the model keeps it.
        String a = id();
        shelves.insert(new Shelf.New(a, "with books", 0));
        aggregates.insert(Shelf.key(a).books(), new Book.New("978-1", "A title", new java.math.BigDecimal("9.50")));
        Shelf s = aggregates.tree(Shelf.key(a));
        Book b = s.books().get(0);
        assertEquals("Shelf/" + a + "/Book/978-1", b.path().text());
        assertEquals("Shelf/" + a, s.path().text());
        aggregates.delete(b.node());
        assertTrue(aggregates.tree(Shelf.key(a)).books().isEmpty(), "deleted by the path the child carried");
    }

    @Test
    void aWriteInAReadOnlyTransactionIsRefused() {
        String a = id();
        assertThrows(IllegalStateException.class, () -> library.writeReadOnly(a));
        assertFalse(shelves.existsById(a));
    }

    @Test
    void asOfReadsTheDataOfThatVersion() {
        String a = id();
        shelves.insert(new Shelf.New(a, "before", 0));
        long v = aggregates.getVersioned(Shelf.key(a)).version();
        shelves.relabel(a, "after");
        assertEquals("before", library.labelAt(a, v));
        assertEquals("after", library.labelNow(a));
    }

    @Test
    void theRepositoryListsAndReadsAggregates() {
        String a = id();
        shelves.insert(new Shelf.New(a, "listed", 3));
        Shelf tree = shelves.aggregate(a);
        assertEquals(3, tree.count());
        assertTrue(tree.isTree());
        boolean seen = false;
        String next = null;
        do {
            var page = next == null ? shelves.findAll(100) : shelves.findAll(next, 100);
            seen |= page.nodes().stream().anyMatch(s -> s.id().equals(a));
            next = page.next();
        } while (next != null && !seen);
        assertTrue(seen, "the listing holds the new shelf");
    }

    @Test
    void healthAndMetrics() {
        assertEquals(Status.UP, health.health(true).getStatus());
        shelves.findById("none-" + N.incrementAndGet());
        Timer t =
                meters.find("oliviadb.client.requests").tag("operation", "read").timer();
        assertTrue(t != null && t.count() >= 1, "reads are measured");
    }
}
