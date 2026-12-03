// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.OliviaDbTemplate;
import com.oliviadb.data.test.BankApp.Account;
import com.oliviadb.data.test.BankApp.Customer;
import com.oliviadb.data.test.BankApp.Customers;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.spring.test.OliviaDbTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Units of work: rollback discards an aggregate's changes, read-only work runs the PROCOPT=G
 * program, reads at a version run in a read-only program of their own.
 */
@OliviaDbTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TransactionsTest {
    @Autowired
    Customers customers;

    @Autowired
    PlatformTransactionManager tm;

    @Autowired
    OliviaDbSystem sys;

    @Autowired
    OliviaDbTemplate template;

    final Calls calls = new Calls();

    @AfterEach
    void clean() {
        sys.observe(null);
        customers.deleteAll();
    }

    static Customer cust(String no) {
        return new Customer(no, "N" + no, "CITY", List.of(new Account("A001", new BigDecimal("1.00"), List.of())));
    }

    @Test
    void rollbackDiscardsTheAggregatesChanges() {
        TransactionTemplate tx = new TransactionTemplate(tm);
        customers.insert(cust("C00001"));
        assertThrows(
                IllegalStateException.class,
                () -> tx.executeWithoutResult(s -> {
                    Customer c = customers.findById("C00001").orElseThrow();
                    List<Account> a = new ArrayList<>(c.accounts());
                    a.set(0, new Account("A001", new BigDecimal("99.00"), List.of()));
                    a.add(new Account("A002", new BigDecimal("2.00"), List.of()));
                    customers.save(c.withAccounts(a));
                    customers.insert(cust("C00002"));
                    throw new IllegalStateException("fail the unit of work");
                }));
        assertFalse(customers.existsById("C00002"));
        tx.executeWithoutResult(s -> assertEquals(
                List.of(new Account("A001", new BigDecimal("1.00"), List.of())),
                customers.findById("C00001").orElseThrow().accounts()));
    }

    @Test
    void readOnlyWorkUsesTheReadOnlyProgram() {
        customers.insert(cust("C00001"));
        sys.observe(calls);
        customers.findById("C00001");
        assertEquals(List.of("OLVSDG GU --"), calls.list(), "a repository read outside a transaction");
        TransactionTemplate ro = new TransactionTemplate(tm);
        ro.setReadOnly(true);
        calls.reset();
        ro.executeWithoutResult(s ->
                assertEquals(1, customers.findByNumberLessThanEqual("C99999").size()));
        assertTrue(
                calls.list().stream().allMatch(c -> c.startsWith("OLVSDG ")),
                calls.list().toString());
        assertThrows(
                InvalidDataAccessApiUsageException.class,
                () -> ro.executeWithoutResult(s -> customers.save(cust("C00002"))));
        calls.reset();
        new TransactionTemplate(tm).executeWithoutResult(s -> customers.findByNumberLessThanEqual("C99999"));
        assertTrue(
                calls.list().stream().allMatch(c -> c.startsWith("OLVSDA ")),
                "joined a read-write transaction: " + calls.list());
    }

    @Test
    void storedVersionsCarryTheClassLayout() throws Exception {
        customers.insert(cust("C00001"));
        java.nio.file.Path f = java.nio.file.Files.createTempFile("oliviadb-export", ".jsonl");
        assertEquals(2, sys.exportJson("BANKDB", -1, f));
        String json = java.nio.file.Files.readString(f).trim();
        java.nio.file.Files.delete(f);
        // Each segment decoded by the layout the mapping recorded with it (the class's).
        String cust = template.layout(Customer.class).id();
        String acct = template.layout(Account.class).id();
        assertEquals(
                "{\"children\":[{\"fields\":{\"ANO\":\"A001\",\"BAL\":1.00},\"layout\":\"" + acct
                        + "\",\"segment\":\"ACCT\"}],"
                        + "\"dbd\":\"BANKDB\",\"fields\":{\"CITY\":\"CITY\",\"CNO\":\"C00001\",\"NAME\":\"NC00001\"},\"layout\":\""
                        + cust + "\",\"segment\":\"CUST\"}",
                json);
    }

    @Test
    void readsAtAVersion() {
        customers.insert(cust("C00001"));
        TransactionTemplate tx = new TransactionTemplate(tm);
        sys.observe(calls);
        tx.executeWithoutResult(s -> {
            customers.insert(cust("C00002"));
            calls.reset();
            // A read-only program at a version: the transaction's uncommitted insert is not there.
            assertEquals(
                    List.of("C00001"),
                    customers.findByNumberGreaterThan("", Long.MAX_VALUE).stream()
                            .map(Customer::number)
                            .toList());
            assertTrue(
                    calls.list().stream().allMatch(c -> c.startsWith("OLVSDG ")),
                    calls.list().toString());
            s.setRollbackOnly();
        });
        assertThrows(
                InvalidDataAccessApiUsageException.class,
                () -> template.asOf(Long.MAX_VALUE).save(cust("C00003")));
        // Source times map to versions only for databases fed by change capture.
        assertTrue(sys.versionAt("BANKDB", Long.MAX_VALUE).isEmpty());
    }
}
