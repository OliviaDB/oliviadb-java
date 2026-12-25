// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.Txn;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OliviaDB/oliviadb#249: the server's refusals are the Spring exceptions of Spring Framework's
 * "Consistent Exception Hierarchy" (Data Access reference), the same at a commit and elsewhere.
 * The statuses and the members of the problem documents are those of core {@code
 * docs/network-api.md} ("Problem documents"; {@code check}: 412 {@code precondition-failed} with
 * {@code path}, {@code field}, {@code op}, {@code expected}).
 */
class AggregateExceptionTranslatorTest {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static OliviaDbException problem(int status, String type, String extra) {
        try {
            JsonNode body = JSON.readTree(
                    "{\"type\":\"" + type + "\",\"detail\":\"refused\"" + (extra.isEmpty() ? "" : "," + extra) + "}");
            return OliviaDbException.of(status, body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> statuses() {
        return Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(403, PermissionDeniedDataAccessException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(404, DataRetrievalFailureException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(409, DuplicateKeyException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(410, OptimisticLockingFailureException.class, true),
                org.junit.jupiter.params.provider.Arguments.of(412, OptimisticLockingFailureException.class, true),
                org.junit.jupiter.params.provider.Arguments.of(413, InvalidDataAccessApiUsageException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(422, InvalidDataAccessApiUsageException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(429, TransientDataAccessResourceException.class, true),
                org.junit.jupiter.params.provider.Arguments.of(503, TransientDataAccessResourceException.class, true),
                org.junit.jupiter.params.provider.Arguments.of(500, DataAccessResourceFailureException.class, false),
                org.junit.jupiter.params.provider.Arguments.of(504, OutcomeUnknownDataAccessException.class, false));
    }

    @ParameterizedTest
    @MethodSource("statuses")
    void eachStatusIsTheRightSpringException(int status, Class<?> type, boolean transientFailure) {
        OliviaDbException e = problem(status, status == 504 ? "outcome-unknown" : "other", "");
        DataAccessException spring = AggregateExceptionTranslator.translate(e, null);
        assertEquals(type, spring.getClass(), "status " + status);
        assertSame(e, spring.getCause());
        // 429 and 503 are retryable (nothing was applied); 403, 404, 422 and the rest are not. A
        // lost update (412) is a concurrency failure, which Spring counts as transient too.
        assertEquals(transientFailure, spring instanceof TransientDataAccessException, "status " + status);
    }

    @Test
    void aFailedCheckIsNotALostUpdate() {
        OliviaDbException check = problem(
                412,
                "precondition-failed",
                "\"path\":\"Account/A-1\",\"field\":\"status\",\"op\":\"check\",\"expected\":\"open\"");
        DataAccessException refused =
                AggregateExceptionTranslator.translate(check, "the transaction was not committed");
        ConditionFailedException c = assertInstanceOf(ConditionFailedException.class, refused);
        assertEquals("status", c.field().orElseThrow());
        assertEquals("Account/A-1", c.path().orElseThrow());
        assertEquals("open", c.expected().orElseThrow());
        // Still the exception that code written before catches.
        assertInstanceOf(OptimisticLockingFailureException.class, refused);

        OliviaDbException lost = problem(412, "precondition-failed", "\"path\":\"Account/A-1\"");
        DataAccessException stale = AggregateExceptionTranslator.translate(lost, "the transaction was not committed");
        assertEquals(OptimisticLockingFailureException.class, stale.getClass());
        assertFalse(stale instanceof ConditionFailedException);
    }

    @Test
    void aCommitThrowsTheSameExceptionsAsTheTranslator() {
        Db db = Mockito.spy(new Db(Mockito.mock(OliviaDbClient.class)));
        AggregateTransactionManager manager = new AggregateTransactionManager(db);
        Mockito.doThrow(problem(403, "forbidden", "")).when(db).commit(Mockito.any(Txn.class));
        assertThrows(
                PermissionDeniedDataAccessException.class,
                () -> new TransactionTemplate(manager).executeWithoutResult(s -> {}));
        Mockito.doThrow(problem(503, "unavailable", "")).when(db).commit(Mockito.any(Txn.class));
        DataAccessException busy = assertThrows(
                DataAccessException.class, () -> new TransactionTemplate(manager).executeWithoutResult(s -> {}));
        assertInstanceOf(TransientDataAccessResourceException.class, busy);
        assertTrue(busy.getMessage().startsWith("the transaction was not committed"), busy.getMessage());
        Mockito.doThrow(problem(412, "precondition-failed", "\"field\":\"balance\",\"op\":\"check\""))
                .when(db)
                .commit(Mockito.any(Txn.class));
        assertThrows(
                ConditionFailedException.class, () -> new TransactionTemplate(manager).executeWithoutResult(s -> {}));
        Mockito.doThrow(problem(412, "precondition-failed", "")).when(db).commit(Mockito.any(Txn.class));
        OptimisticLockingFailureException lost = assertThrows(
                OptimisticLockingFailureException.class,
                () -> new TransactionTemplate(manager).executeWithoutResult(s -> {}));
        assertFalse(lost instanceof ConditionFailedException);
    }

    /**
     * OliviaDB/oliviadb#326: a {@code where} that does not hold is 412 {@code condition-failed} (core {@code
     * spec/native-protocol.md} 4.11). One that is not a plain comparison has no {@code field}; it is still a
     * refusal of the data, not a lost update, and Spring code tells which condition it was by its name.
     */
    @Test
    void aFailedConditionIsNotALostUpdateAndNamesItself() {
        OliviaDbException e = problem(
                412,
                "condition-failed",
                "\"path\":\"Account/A-1\",\"condition_name\":\"funds\",\"phase\":\"after\",\"condition\":0");
        ConditionFailedException c =
                assertInstanceOf(ConditionFailedException.class, AggregateExceptionTranslator.translate(e, null));
        assertEquals("funds", c.conditionName().orElseThrow());
        assertEquals("Account/A-1", c.path().orElseThrow());
        assertTrue(c.field().isEmpty());
    }

    @Test
    void itIsAPersistenceExceptionTranslatorForTheServersRefusalsOnly() {
        var translator = new AggregateExceptionTranslator();
        assertInstanceOf(
                PermissionDeniedDataAccessException.class,
                translator.translateExceptionIfPossible(problem(403, "forbidden", "")));
        assertNull(translator.translateExceptionIfPossible(new IllegalStateException("not the server's")));
    }

    @Test
    void aUniqueIndexRefusalNamesTheIndexAndTheExistingNode() {
        OliviaDbException e =
                problem(409, "conflict", "\"index\":\"entry_by_ref\",\"existing\":\"Account/A-1/Entry/5\"");
        DuplicateIndexKeyException d =
                assertInstanceOf(DuplicateIndexKeyException.class, AggregateExceptionTranslator.translate(e, null));
        assertEquals("entry_by_ref", d.index());
        assertEquals("Account/A-1/Entry/5", d.existingPath().orElseThrow());
        assertInstanceOf(DuplicateKeyException.class, d);
        // A 409 without an index stays a plain DuplicateKeyException.
        assertEquals(
                DuplicateKeyException.class,
                AggregateExceptionTranslator.translate(problem(409, "conflict", ""), null)
                        .getClass());
    }

    @Test
    void aLostConnectionAfterTheSendIsOutcomeUnknownNotAResourceFailure() {
        var lost = problem(504, "outcome-unknown", "\"retryable\":false");
        DataAccessException spring = AggregateExceptionTranslator.translate(lost, null);
        assertInstanceOf(OutcomeUnknownDataAccessException.class, spring);
        assertFalse(spring instanceof DataAccessResourceFailureException);
        assertFalse(spring instanceof TransientDataAccessException);
        assertSame(lost, spring.getCause());
    }

    /** Outcome unknown is not "not committed": the message of a commit must not say the write did not happen. */
    @Test
    void anOutcomeUnknownCommitDoesNotSayTheTransactionWasNotCommitted() {
        var lost = problem(504, "outcome-unknown", "\"retryable\":false");
        DataAccessException spring = AggregateExceptionTranslator.translate(lost, "the transaction was not committed");
        assertInstanceOf(OutcomeUnknownDataAccessException.class, spring);
        assertFalse(spring.getMessage().contains("was not committed"), spring.getMessage());
        assertTrue(spring.getMessage().contains("unknown"), spring.getMessage());
    }
}
