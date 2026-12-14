// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import java.util.Objects;
import liquibase.database.Database;
import liquibase.statement.AbstractSqlStatement;

/**
 * Liquibase statement produced by {@link BackfillChange} and executed by
 * {@link OliviaDbExecutor}.
 */
public final class BackfillStatement extends AbstractSqlStatement {
    private final BackfillRunner.Step step;
    private final BackfillRunner.Options options;

    public BackfillStatement(BackfillRunner.Step step, BackfillRunner.Options options) {
        this.step = Objects.requireNonNull(step, "step");
        this.options = Objects.requireNonNull(options, "options");
    }

    public BackfillRunner.Step step() {
        return step;
    }

    public BackfillRunner.Options options() {
        return options;
    }

    @Override
    public String getFormattedStatement(Database database) {
        return toString();
    }

    @Override
    public String toString() {
        return "backfillField("
                + step.name()
                + ": "
                + BackfillRunner.Step.canonicalStatement(step.types(), step.from(), step.to(), step.onlyDefault())
                + ", pageSize="
                + options.pageSize()
                + ", concurrency="
                + options.concurrency()
                + ", dryRun="
                + options.dryRun()
                + ")";
    }
}
