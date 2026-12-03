// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.test.BankApp.Account;
import com.oliviadb.data.test.BankApp.Customer;
import com.oliviadb.data.test.BankApp.Customers;
import com.oliviadb.data.test.BankApp.Txn;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.spring.test.OliviaDbTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;

/**
 * Aggregates through a repository, inside @OliviaDbTest's rolled-back transactions: insert and
 * read back, lazy nested iteration with the DL/I calls counted (one call per segment and one
 * per collection end, nothing else), and saving only what changed (dirty tracking).
 */
@OliviaDbTest
class AggregateTest {
    @Autowired
    Customers customers;

    @Autowired
    OliviaDbSystem sys;

    final Calls calls = new Calls();

    static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    static List<Customer> bank() {
        return List.of(
                new Customer(
                        "C00001",
                        "SMITH",
                        "LONDON",
                        List.of(
                                new Account(
                                        "A001",
                                        d("100.00"),
                                        List.of(
                                                new Txn("20260101", d("10.00")),
                                                new Txn("20260102", d("-2.50")),
                                                new Txn("20260102", d("7.25")))),
                                new Account("A002", d("-5.00"), List.of()))),
                new Customer(
                        "C00002",
                        "JONES",
                        "PARIS",
                        List.of(new Account("A003", d("0.00"), List.of(new Txn("20260105", d("1.00")))))),
                new Customer("C00003", "SMITH", "ROME", List.of()));
    }

    @Autowired
    com.oliviadb.data.OliviaDbTemplate template;

    @BeforeEach
    void load() {
        BankApp.WRITES.clear();
        for (Customer c : bank()) {
            customers.insert(c);
        }
        sys.observe(calls);
    }

    @AfterEach
    void stop() {
        sys.observe(null);
    }

    @Test
    void readBackAsInserted() {
        assertEquals(bank().get(0), customers.findById("C00001").orElseThrow());
        assertEquals(bank(), customers.findAll());
        assertTrue(customers.findById("C99999").isEmpty());
        assertEquals(3, customers.count());
        assertThrows(DuplicateKeyException.class, () -> customers.insert(new Customer("C00002", "X", "Y", List.of())));
        // Every ISRT was announced to the layout hook with the class's layout.
        String cust = template.layout(Customer.class).id();
        String acct = template.layout(Account.class).id();
        assertEquals(List.of("ISRT CUST " + cust + " 0", "ISRT ACCT " + acct + " 0"), BankApp.WRITES.subList(0, 2));
        assertEquals(10 + 1, BankApp.WRITES.size(), "10 segments and the refused duplicate");
    }

    @Test
    void nestedIterationReadsEachSegmentOnce() {
        calls.reset();
        List<String> seen = new ArrayList<>();
        try (Stream<Customer> s = customers.streamAll()) {
            s.forEach(c -> {
                seen.add(c.number());
                for (Account a : c.accounts()) {
                    seen.add(a.number());
                    for (Txn t : a.transactions()) {
                        seen.add(t.date());
                    }
                }
            });
        }
        assertEquals(
                List.of(
                        "C00001",
                        "A001",
                        "20260101",
                        "20260102",
                        "20260102",
                        "A002",
                        "C00002",
                        "A003",
                        "20260105",
                        "C00003"),
                seen);
        // 10 segments, 6 collections (3 of accounts, 3 of transactions) ended by GE, the roots ended by one call.
        assertEquals(10 + 6 + 1, calls.count(), calls.list().toString());
        assertEquals(1, calls.count("GU"));
        assertEquals(16, calls.count("GN"));
    }

    @Test
    void childrenOfAnAggregateReadOutOfOrder() {
        // The accounts of the first customer after the second was read: a reposition, same result.
        List<Customer> all = customers.findAll();
        assertEquals(
                List.of("A003"),
                all.get(1).accounts().stream().map(Account::number).toList());
        assertEquals(
                List.of("A001", "A002"),
                all.get(0).accounts().stream().map(Account::number).toList());
        assertEquals(3, all.get(0).accounts().get(0).transactions().size());
    }

    @Test
    void childrenOfRootsReadThroughAnIndex() {
        List<Customer> smiths = customers.findByName("SMITH");
        assertEquals(
                List.of("C00001", "C00003"),
                smiths.stream().map(Customer::number).toList());
        assertEquals(bank().get(0).accounts(), smiths.get(0).accounts());
        assertEquals(List.of(), smiths.get(1).accounts());
        // A key-range stream: nested reading goes on from the position.
        calls.reset();
        List<String> seen = new ArrayList<>();
        try (Stream<Customer> s = customers.findByNumberGreaterThan("C00001")) {
            s.forEach(c -> c.accounts().forEach(a -> seen.add(c.number() + "/" + a.number())));
        }
        assertEquals(List.of("C00002/A003"), seen);
        assertEquals(
                1 + 1 + 1 + 1 + 1 + 1,
                calls.count(),
                "C00002, A003, end of its accounts, C00003, end of its accounts, end: " + calls.list());
    }

    @Test
    void saveWritesOnlyWhatChanged() {
        Customer c = customers.findById("C00001").orElseThrow();
        List<Account> accts = new ArrayList<>(c.accounts());
        Account a1 = accts.get(0);
        accts.set(0, new Account(a1.number(), d("150.00"), a1.transactions()));
        calls.reset();
        customers.save(c.withAccounts(accts));
        // The root and A002 are unchanged, the transactions were never read: GHU and REPL of A001.
        assertEquals(List.of("OLVSDA GHU --", "OLVSDA REPL --"), calls.list());
        calls.reset();
        customers.save(c.withAccounts(accts));
        assertEquals(List.of(), calls.list(), "saved again unchanged: no call");
        Customer back = customers.findById("C00001").orElseThrow();
        assertEquals(d("150.00"), back.accounts().get(0).balance());
        assertEquals(3, back.accounts().get(0).transactions().size());
    }

    @Test
    void saveInsertsAndDeletesChildren() {
        Customer c = customers.findById("C00001").orElseThrow();
        List<Account> accts = new ArrayList<>(c.accounts());
        accts.remove(1);
        accts.add(new Account("A009", d("9.99"), List.of(new Txn("20260301", d("1.00")))));
        calls.reset();
        customers.save(c.withAccounts(accts).withCity("LEEDS"));
        assertEquals(1, calls.count("REPL"), calls.list().toString());
        assertEquals(1, calls.count("DLET"));
        assertEquals(2, calls.count("ISRT"));
        assertEquals(
                List.of(
                        new Account(
                                "A001",
                                d("100.00"),
                                bank().get(0).accounts().get(0).transactions()),
                        new Account("A009", d("9.99"), List.of(new Txn("20260301", d("1.00"))))),
                customers.findById("C00001").orElseThrow().accounts());
        assertEquals("LEEDS", customers.findById("C00001").orElseThrow().city());
    }

    @Test
    void saveOfAnAggregateNotReadComparesWithTheDatabase() {
        Customer c = bank().get(1);
        Account a = c.accounts().get(0);
        customers.save(c.withAccounts(
                List.of(new Account(a.number(), a.balance(), List.of(new Txn("20260105", d("2.00")))))));
        assertEquals(1, calls.count("REPL"), calls.list().toString());
        assertEquals(0, calls.count("ISRT") + calls.count("DLET"));
        assertEquals(
                d("2.00"),
                customers
                        .findById("C00002")
                        .orElseThrow()
                        .accounts()
                        .get(0)
                        .transactions()
                        .get(0)
                        .amount());
    }

    @Test
    void duplicateKeysAreTrackedByOccurrence() {
        Customer c = customers.findById("C00001").orElseThrow();
        Account a = c.accounts().get(0);
        List<Txn> ts = new ArrayList<>(a.transactions());
        // The second of the two transactions dated 20260102.
        ts.set(2, new Txn("20260102", d("8.00")));
        List<Account> accts = new ArrayList<>(c.accounts());
        accts.set(0, new Account(a.number(), a.balance(), ts));
        customers.save(c.withAccounts(accts));
        assertEquals(
                List.of(
                        new Txn("20260101", d("10.00")),
                        new Txn("20260102", d("-2.50")),
                        new Txn("20260102", d("8.00"))),
                customers.findById("C00001").orElseThrow().accounts().get(0).transactions());
        // Delete the first of them: the second stays.
        ts.remove(1);
        customers.save(c.withAccounts(
                List.of(new Account(a.number(), a.balance(), ts), c.accounts().get(1))));
        assertEquals(
                List.of(new Txn("20260101", d("10.00")), new Txn("20260102", d("8.00"))),
                customers.findById("C00001").orElseThrow().accounts().get(0).transactions());
    }

    @Test
    void deleteRemovesTheAggregate() {
        customers.deleteById("C00001");
        assertFalse(customers.existsById("C00001"));
        assertEquals(
                List.of("C00002", "C00003"),
                customers.findAll().stream().map(Customer::number).toList());
    }
}
