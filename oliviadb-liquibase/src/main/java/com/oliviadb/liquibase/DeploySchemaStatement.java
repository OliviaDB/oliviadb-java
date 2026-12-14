// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import java.util.Objects;
import liquibase.database.Database;
import liquibase.statement.AbstractSqlStatement;

/**
 * Liquibase statement produced by {@link DeploySchemaChange} and executed by
 * {@link OliviaDbExecutor}.
 */
public final class DeploySchemaStatement extends AbstractSqlStatement {
    private final String schemaText;
    private final String sourceDescription;
    private final String changeSetId;
    private final boolean allowBreaking;
    private final boolean checkProfiles;

    public DeploySchemaStatement(
            String schemaText,
            String sourceDescription,
            String changeSetId,
            boolean allowBreaking,
            boolean checkProfiles) {
        this.schemaText = Objects.requireNonNull(schemaText, "schemaText");
        this.sourceDescription = sourceDescription == null ? "inline" : sourceDescription;
        this.changeSetId = changeSetId;
        this.allowBreaking = allowBreaking;
        this.checkProfiles = checkProfiles;
    }

    public String schemaText() {
        return schemaText;
    }

    public String sourceDescription() {
        return sourceDescription;
    }

    public String changeSetId() {
        return changeSetId;
    }

    public boolean allowBreaking() {
        return allowBreaking;
    }

    public boolean checkProfiles() {
        return checkProfiles;
    }

    @Override
    public String getFormattedStatement(Database database) {
        return toString();
    }

    @Override
    public String toString() {
        return "deploySchema("
                + sourceDescription
                + ", allowBreaking="
                + allowBreaking
                + ", checkProfiles="
                + checkProfiles
                + ")";
    }
}
