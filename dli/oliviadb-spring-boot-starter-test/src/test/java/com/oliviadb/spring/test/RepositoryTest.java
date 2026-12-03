// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.spring.test.TestApp.Part;
import com.oliviadb.spring.test.TestApp.Parts;
import com.oliviadb.spring.test.TestApp.Stock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;

/** Repository operations inside @OliviaDbTest's rolled-back transactions. */
@OliviaDbTest
class RepositoryTest {
    @Autowired
    Parts parts;

    @Test
    void crudAndChildren() {
        parts.save(new Part("P00001", "BOLT"));
        parts.save(new Part("P00002", "NUT"));
        parts.insertChild(List.of("P00001"), new Stock("WH01", 120));
        parts.insertChild(List.of("P00001"), new Stock("WH02", 30));
        assertEquals(Optional.of(new Part("P00001", "BOLT")), parts.findById("P00001"));
        assertEquals(Optional.empty(), parts.findById("P99999"));
        assertEquals(List.of(new Stock("WH01", 120), new Stock("WH02", 30)), parts.stock("P00001"));
        assertEquals(150, parts.totalStock("P00001"));
        assertEquals(2, parts.count());
        // save of an existing key replaces; its dependents stay.
        parts.save(new Part("P00001", "HEX BOLT"));
        assertEquals("HEX BOLT", parts.findById("P00001").orElseThrow().description());
        assertEquals(2, parts.stock("P00001").size());
        // A second dependent with the same key: II, a duplicate key.
        assertThrows(DuplicateKeyException.class, () -> parts.insertChild(List.of("P00001"), new Stock("WH01", 1)));
        parts.deleteById("P00001");
        assertFalse(parts.existsById("P00001"));
        assertEquals(List.of(new Part("P00002", "NUT")), parts.findAll());
    }

    @Test
    void eachTestStartsEmpty() {
        // The other test's updates were backed out with its transaction.
        assertEquals(0, parts.count());
    }
}
