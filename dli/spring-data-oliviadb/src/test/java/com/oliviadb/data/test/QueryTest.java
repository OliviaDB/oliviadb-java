// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.ProgramCatalog;
import com.oliviadb.data.test.BankApp.CityOf;
import com.oliviadb.data.test.BankApp.Customer;
import com.oliviadb.data.test.BankApp.Customers;
import com.oliviadb.data.test.BankApp.NameOnly;
import com.oliviadb.dli.OliviaDbSystem;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;

/** Derived queries: key and index plans, filters, paging, projections with field sensitivity. */
@com.oliviadb.spring.test.OliviaDbTest
class QueryTest {
    @Autowired
    Customers customers;

    @Autowired
    OliviaDbSystem sys;

    @Autowired
    ProgramCatalog catalog;

    final Calls calls = new Calls();

    static Customer c(String no, String name, String city) {
        return new Customer(no, name, city, List.of());
    }

    @BeforeEach
    void load() {
        customers.insert(c("C00001", "SMITH", "LONDON"));
        customers.insert(c("C00002", "JONES", "PARIS"));
        customers.insert(c("C00003", "SMITH", "ROME"));
        customers.insert(c("C00004", "BROWN", "LONDON"));
        customers.insert(c("D00001", "ADAMS", "PARIS"));
        sys.observe(calls);
    }

    @AfterEach
    void stop() {
        sys.observe(null);
    }

    static List<String> numbers(List<Customer> cs) {
        return cs.stream().map(Customer::number).toList();
    }

    @Test
    void byKey() {
        calls.reset();
        assertEquals("JONES", customers.findByNumber("C00002").orElseThrow().name());
        assertEquals(List.of("OLVSDA GU --"), calls.list(), "one qualified GU");
        assertTrue(customers.findByNumber("C00009").isEmpty());
        assertEquals(List.of("C00001", "C00002", "C00003", "C00004"), numbers(customers.findByNumberStartingWith("C")));
        assertEquals(List.of("C00002", "C00003"), numbers(customers.findByNumberBetween("C00002", "C00003")));
        try (Stream<Customer> s = customers.findByNumberGreaterThan("C00003")) {
            assertEquals(List.of("C00004", "D00001"), s.map(Customer::number).toList());
        }
        assertEquals(4, customers.countByNumberStartingWith("C"));
        // Key and a filter: the SSA selects C*, the city is checked on what comes back.
        assertEquals(List.of("C00001", "C00004"), numbers(customers.findByNumberStartingWithAndCity("C", "LONDON")));
    }

    @Test
    void byIndex() {
        calls.reset();
        assertEquals(List.of("C00001", "C00003"), numbers(customers.findByName("SMITH")));
        // GU, GN, and the GN that ends the selection: in the index's sequence, no other root read.
        assertEquals(3, calls.count(), calls.list().toString());
        assertTrue(customers.existsByName("ADAMS"));
        assertFalse(customers.existsByName("NOBODY"));
        assertTrue(catalog.source(false).contains("PROCSEQ=BANKXN"), catalog.source(false));
    }

    @Test
    void scanWhenAllowed() {
        assertEquals(List.of("C00002", "D00001"), numbers(customers.findByCity("PARIS")));
    }

    @Test
    void sliceGoesOnFromThePosition() {
        calls.reset();
        Slice<Customer> s1 = customers.findByNumberGreaterThanEqual("C", PageRequest.of(0, 2));
        assertEquals(List.of("C00001", "C00002"), numbers(s1.getContent()));
        assertTrue(s1.hasNext());
        assertEquals(3, calls.count(), "GU, GN, and one GN read ahead");
        calls.reset();
        Slice<Customer> s2 = customers.findByNumberGreaterThanEqual("C", s1.nextPageable());
        assertEquals(List.of("C00003", "C00004"), numbers(s2.getContent()));
        assertEquals(
                2,
                calls.count(),
                "the root read ahead, one GN and one read ahead: no skipping from the start " + calls.list());
        Slice<Customer> s3 = customers.findByNumberGreaterThanEqual("C", s2.nextPageable());
        assertEquals(List.of("D00001"), numbers(s3.getContent()));
        assertFalse(s3.hasNext());
        // Out of order: skips from the start.
        assertEquals(
                List.of("C00003", "C00004"),
                numbers(customers
                        .findByNumberGreaterThanEqual("C", PageRequest.of(1, 2))
                        .getContent()));
    }

    @Test
    void pageAndWindow() {
        Page<Customer> p = customers.findByNumberLessThan("D", PageRequest.of(1, 3));
        assertEquals(List.of("C00004"), numbers(p.getContent()));
        assertEquals(4, p.getTotalElements());
        Window<Customer> w = customers.findFirst2ByNumberGreaterThanEqual("C", ScrollPosition.keyset());
        assertEquals(List.of("C00001", "C00002"), numbers(w.getContent()));
        assertTrue(w.hasNext());
        calls.reset();
        w = customers.findFirst2ByNumberGreaterThanEqual("C", w.positionAt(w.size() - 1));
        assertEquals(List.of("C00003", "C00004"), numbers(w.getContent()));
        assertEquals("OLVSDA GU --", calls.list().get(0), "a keyset position is a qualified GU after the last key");
        w = customers.findFirst2ByNumberGreaterThanEqual("C", w.positionAt(w.size() - 1));
        assertEquals(List.of("D00001"), numbers(w.getContent()));
        assertFalse(w.hasNext());
        w = customers.findFirst2ByNumberGreaterThanEqual("C", ScrollPosition.offset(1));
        assertEquals(List.of("C00003", "C00004"), numbers(w.getContent()));
    }

    @Test
    void sortingIsTheDatabases() {
        assertEquals(5, customers.findAll(Sort.by("number")).size());
        assertThrows(InvalidDataAccessApiUsageException.class, () -> customers.findAll(Sort.by("name")));
    }

    @Test
    void projectionsReadOnlyTheirFields() {
        List<NameOnly> names = customers.findNamesByNumberStartingWith("C");
        assertEquals(
                List.of("SMITH", "JONES", "SMITH", "BROWN"),
                names.stream().map(NameOnly::getName).toList());
        assertEquals("C00002", names.get(1).getNumber());
        List<CityOf> cities = customers.findCitiesByNameStartingWith("S");
        assertEquals(List.of(new CityOf("SMITH", "LONDON"), new CityOf("SMITH", "ROME")), cities);
        // The view holds the key and the city only: the city's bytes come right after the key.
        assertEquals(
                List.of("LONDON", "PARIS", "ROME", "LONDON"),
                customers.findCityOnlyByNumberStartingWith("C").stream()
                        .map(BankApp.CityOnly::getCity)
                        .toList());
        // The PCBs of the projections: field sensitivity, the key first.
        String src = catalog.source(false);
        // "P": the next statement is a PCB, or PSBGEN when this PCB was planned last (the query methods are
        // planned in the order the JVM gives them).
        assertTrue(
                src.contains(
                        "PROCOPT=G,KEYLEN=18\n         SENSEG NAME=CUST,PARENT=0\n         SENFLD NAME=CNO,START=1\n         SENFLD NAME=NAME,START=7\n         P"),
                src);
        assertTrue(src.contains("SENFLD NAME=CNO,START=1\n         SENFLD NAME=CITY,START=7\n"), src);
        assertTrue(
                src.contains(
                        "PROCOPT=G,KEYLEN=255,            X\n               PROCSEQ=BANKXN\n         SENSEG NAME=CUST,PARENT=0\n"
                                + "         SENFLD NAME=CNO,START=1\n         SENFLD NAME=NAME,START=7\n         SENFLD NAME=CITY,START=19\n"),
                src);
    }
}
