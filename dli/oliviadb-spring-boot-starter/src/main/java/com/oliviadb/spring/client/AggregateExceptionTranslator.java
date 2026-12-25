// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.dao.support.PersistenceExceptionTranslator;

/**
 * The Spring exception of a refusal or failure of the server, the same wherever the call is made:
 * at the commit of a transaction ({@link AggregateTransactionManager}), in a repository, and for
 * any {@code @Repository} bean (this is a {@link PersistenceExceptionTranslator}). The status
 * is the server's (core {@code docs/network-api.md}, "Problem documents"); the types are those of
 * Spring's data access exception hierarchy (Spring Framework Reference, "Data Access", "Consistent
 * Exception Hierarchy"):
 *
 * <ul>
 *   <li>403: {@link PermissionDeniedDataAccessException};
 *   <li>404: {@link DataRetrievalFailureException};
 *   <li>409: {@link DuplicateKeyException}; one that a unique index refused is a {@link
 *       DuplicateIndexKeyException} with the index and the existing node's path;
 *   <li>412: {@link ConditionFailedException} for a failed {@code check} or a {@code where} or {@code after}
 *       condition, else {@link OptimisticLockingFailureException} (a node changed since it was read);
 *   <li>410 (a version older than the history kept): {@link OptimisticLockingFailureException}, the
 *       caller's copy is stale either way;
 *   <li>400, 413, 422: {@link InvalidDataAccessApiUsageException} (the request is wrong or too
 *       large: sending it again does not help);
 *   <li>429, 503: {@link TransientDataAccessResourceException} (the request was not applied; sending
 *       it again later is safe);
 *   <li>504 and a connection lost after the request was sent (the write may have been applied):
 *       {@link OutcomeUnknownDataAccessException}, never a retry;
 *   <li>any other status: {@link DataAccessResourceFailureException}, whose cause says which.
 * </ul>
 *
 * The {@link OliviaDbException} is the cause of each.
 */
public final class AggregateExceptionTranslator implements PersistenceExceptionTranslator {
    @Override
    public DataAccessException translateExceptionIfPossible(RuntimeException ex) {
        return ex instanceof OliviaDbException e ? translate(e, null) : null;
    }

    /** Whether {@code e} is a 412 of a failed {@code check} (it names the field), not of an {@code unchangedSince}. */
    static boolean failedCheck(OliviaDbException e) {
        return e.status() == 412
                && (e.problem().has("field")
                        || "check".equals(e.problem().path("op").asText("")));
    }

    /**
     * The Spring exception for {@code e}; {@code what} (may be null) starts the message, as in
     * "the transaction was not committed".
     */
    public static DataAccessException translate(OliviaDbException e, String what) {
        if (e instanceof OliviaDbException.OutcomeUnknownException) {
            // Not "was not committed": it may have been.
            return new OutcomeUnknownDataAccessException(
                    (what == null ? "" : "the outcome of the call is unknown (it may have been applied): ")
                            + e.getMessage(),
                    e);
        }
        String message = (what == null ? "" : what + ": ") + e.getMessage();
        return switch (e.status()) {
            case 403 -> new PermissionDeniedDataAccessException(message, e);
            case 404 -> new DataRetrievalFailureException(message, e);
            case 409 ->
                e.index().isPresent()
                        ? new DuplicateIndexKeyException(message, e)
                        : new DuplicateKeyException(message, e);
            case 412 ->
                failedCheck(e) || e instanceof OliviaDbException.ConditionFailedException
                        ? new ConditionFailedException(
                                what == null ? "a check of the transaction failed: " + e.getMessage() : message, e)
                        : new OptimisticLockingFailureException(
                                what == null
                                        ? "a precondition failed: " + e.getMessage()
                                        : "a precondition of the transaction failed: nothing was written",
                                e);
            case 410 -> new OptimisticLockingFailureException(message, e);
            case 400, 413, 422 -> new InvalidDataAccessApiUsageException(message, e);
            case 429, 503 -> new TransientDataAccessResourceException(message, e);
            default -> new DataAccessResourceFailureException(message, e);
        };
    }
}
