// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Txn;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.NestedTransactionNotSupportedException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Expected behaviour comes from the Spring Framework reference, "Transaction Propagation"
 * (https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html):
 * REQUIRES_NEW uses an independent transaction that commits or rolls back without affecting the
 * outer one; a participating (REQUIRED) transaction that fails marks the whole transaction
 * rollback-only and the outer commit throws UnexpectedRollbackException; NESTED needs savepoints.
 */
class AggregateTransactionManagerTest {
    private final Db db = Mockito.spy(new Db(Mockito.mock(OliviaDbClient.class)));
    private final AggregateTransactionManager manager = new AggregateTransactionManager(db);

    private TransactionTemplate template(int propagation) {
        TransactionTemplate t = new TransactionTemplate(manager);
        t.setPropagationBehavior(propagation);
        return t;
    }

    @Test
    void requiresNewCommitsIndependentlyAndRestoresOuterTransaction() {
        var expected = new ArrayList<Txn>();
        var committed = new ArrayList<Txn>();
        Mockito.doAnswer(call -> {
                    committed.add(call.getArgument(0));
                    return call.callRealMethod();
                })
                .when(db)
                .commit(Mockito.any(Txn.class));
        template(TransactionDefinition.PROPAGATION_REQUIRED).executeWithoutResult(outerStatus -> {
            Txn outer = AggregateTransactionManager.current(db);
            template(TransactionDefinition.PROPAGATION_REQUIRES_NEW).executeWithoutResult(innerStatus -> {
                Txn inner = AggregateTransactionManager.current(db);
                assertNotSame(outer, inner);
                expected.add(inner);
            });
            assertEquals(List.copyOf(expected), committed, "only the inner transaction has committed");
            assertSame(outer, AggregateTransactionManager.current(db));
            expected.add(outer);
        });
        assertEquals(expected, committed);
        assertNull(AggregateTransactionManager.current(db));
    }

    @Test
    void requiresNewRollbackDoesNotRollBackOuterTransaction() {
        template(TransactionDefinition.PROPAGATION_REQUIRED).executeWithoutResult(outerStatus -> {
            Txn outer = AggregateTransactionManager.current(db);
            template(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
                    .executeWithoutResult(innerStatus -> innerStatus.setRollbackOnly());
            assertSame(outer, AggregateTransactionManager.current(db));
        });
        Mockito.verify(db).commit(Mockito.any(Txn.class));
        assertNull(AggregateTransactionManager.current(db));
    }

    @Test
    void caughtFailureInParticipatingTransactionStillRollsBackOuter() {
        var required = template(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThrows(
                UnexpectedRollbackException.class,
                () -> required.executeWithoutResult(outer -> {
                    Txn txn = AggregateTransactionManager.current(db);
                    assertThrows(
                            IllegalStateException.class,
                            () -> required.executeWithoutResult(inner -> {
                                assertSame(txn, AggregateTransactionManager.current(db));
                                throw new IllegalStateException("participating method failed");
                            }));
                }));
        Mockito.verify(db, Mockito.never()).commit(Mockito.any(Txn.class));
        assertNull(AggregateTransactionManager.current(db));
    }

    @Test
    void notSupportedSuspendsAndNestedIsRefused() {
        template(TransactionDefinition.PROPAGATION_REQUIRED).executeWithoutResult(status -> {
            Txn outer = AggregateTransactionManager.current(db);
            template(TransactionDefinition.PROPAGATION_NOT_SUPPORTED)
                    .executeWithoutResult(suspended -> assertNull(AggregateTransactionManager.current(db)));
            assertSame(outer, AggregateTransactionManager.current(db));
            var refused = assertThrows(
                    NestedTransactionNotSupportedException.class,
                    () -> template(TransactionDefinition.PROPAGATION_NESTED).executeWithoutResult(nested -> {}));
            // OliviaDB/oliviadb#135: the text must not send the reader to a property that cannot help.
            assertFalse(refused.getMessage().contains("nestedTransactionAllowed"), refused.getMessage());
            assertTrue(refused.getMessage().contains("savepoints"), refused.getMessage());
            assertSame(outer, AggregateTransactionManager.current(db));
        });
    }
}
