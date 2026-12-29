// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import java.util.Optional;
import org.springframework.dao.OptimisticLockingFailureException;

/**
 * A {@code check} of the transaction did not hold (412 {@code precondition-failed} with the
 * {@code field} that differs), or a {@code where} or {@code after} condition of a write (412 {@code
 * condition-failed}, {@link #conditionName()}): a refusal of the data, such as "account closed" or "insufficient
 * funds", not a lost update. It is an {@link OptimisticLockingFailureException}, as before, so code
 * that catches that still catches it; catch this first to tell the two apart (a plain {@code
 * OptimisticLockingFailureException} is a node that changed since it was read: read it again and
 * retry; this one is the same answer until the data change, and nothing was written either way).
 * OliviaDB/oliviadb#249.
 */
public class ConditionFailedException extends OptimisticLockingFailureException {
    private final transient OliviaDbException cause;

    /** Creates a condition-failed exception wrapping the HTTP 412 {@code cause}. */
    public ConditionFailedException(String message, OliviaDbException cause) {
        super(message, cause);
        this.cause = cause;
    }

    /** The name of the {@code where}, {@code after} or declared condition that did not hold, when it has one. */
    public Optional<String> conditionName() {
        var n = cause.problem().path("condition_name");
        return n.isTextual() ? Optional.of(n.asText()) : Optional.empty();
    }

    /**
     * The declared condition of the type {@code type} that was refused, as {@link
     * OliviaDbException.ConditionFailedException#condition} of the cause.
     *
     * @param type a generated condition enum ({@code Account.Condition.class})
     * @param <C> the enum
     * @return the constant, or empty
     */
    public <C extends Enum<C> & com.oliviadb.client.DeclaredCondition> Optional<C> condition(Class<C> type) {
        return cause instanceof OliviaDbException.ConditionFailedException c ? c.condition(type) : Optional.empty();
    }

    /** The field whose value differs from the one the check wanted. */
    public Optional<String> field() {
        return cause.field();
    }

    /** The path of the node the check read. */
    public Optional<String> path() {
        var n = cause.problem().path("path");
        return n.isTextual() ? Optional.of(n.asText()) : Optional.empty();
    }

    /** The condition the field did not meet, as the server states it ({@code expected}), when it does. */
    public Optional<String> expected() {
        var n = cause.problem().get("expected");
        return n == null || n.isNull() ? Optional.empty() : Optional.of(n.isTextual() ? n.asText() : n.toString());
    }
}
