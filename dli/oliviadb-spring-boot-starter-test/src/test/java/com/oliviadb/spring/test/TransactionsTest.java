// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.spring.DliTemplate;
import com.oliviadb.spring.OliviaDbHealthIndicator;
import com.oliviadb.spring.test.TestApp.Part;
import com.oliviadb.spring.test.TestApp.Parts;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Units of work through Spring's transaction API: a transaction's DL/I updates are
 * committed together at its end, or discarded when it rolls back (TransactionTemplate:
 * a runtime exception rolls back); outside a transaction each template call commits by
 * itself. Health and call metrics of the same context.
 */
@OliviaDbTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TransactionsTest {
    @Autowired
    Parts parts;

    @Autowired
    PlatformTransactionManager tm;

    @Autowired
    DliTemplate template;

    @Autowired
    OliviaDbSystem sys;

    @Autowired
    OliviaDbHealthIndicator health;

    @Autowired
    MeterRegistry meters;

    @Test
    void commitRollbackAndAutoCommit() {
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.executeWithoutResult(s -> {
            parts.save(new Part("T00001", "KEPT"));
            parts.save(new Part("T00002", "KEPT TOO"));
        });
        assertTrue(parts.existsById("T00001") && parts.existsById("T00002"));
        assertThrows(
                IllegalStateException.class,
                () -> tx.executeWithoutResult(s -> {
                    parts.save(new Part("T00003", "DISCARDED"));
                    parts.deleteById("T00001");
                    throw new IllegalStateException("fail the unit of work");
                }));
        assertFalse(parts.existsById("T00003"));
        assertTrue(parts.existsById("T00001"), "the delete was backed out");
        tx.executeWithoutResult(s -> {
            parts.save(new Part("T00004", "ROLLBACK ONLY"));
            s.setRollbackOnly();
        });
        assertFalse(parts.existsById("T00004"));
        // No transaction: each call is its own unit of work.
        parts.deleteById("T00001");
        parts.deleteById("T00002");
        assertEquals(0, parts.count());
    }

    @Test
    void healthAndMetrics() {
        assertEquals(Status.UP, health.health(true).getStatus());
        parts.findById("NONE00");
        var t = meters.find("oliviadb.dli.calls")
                .tag("psb", "PARTPSB")
                .tag("pcb", "PARTDB")
                .tag("function", "GU")
                .tag("status", "GE")
                .timer();
        assertNotNull(t);
        assertTrue(t.count() >= 1);
    }
}
