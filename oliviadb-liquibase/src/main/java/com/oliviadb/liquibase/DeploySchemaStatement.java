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

    /** Creates a Liquibase statement carrying the candidate schema text and deployment options. */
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

    /** Returns the candidate {@code .olv} schema text to deploy. */
    public String schemaText() {
        return schemaText;
    }

    /** Returns a human-readable source path or {@code "inline"}. */
    public String sourceDescription() {
        return sourceDescription;
    }

    /** Returns the Liquibase changeset identifier associated with this deployment. */
    public String changeSetId() {
        return changeSetId;
    }

    /** Returns whether breaking plan changes are allowed. */
    public boolean allowBreaking() {
        return allowBreaking;
    }

    /** Returns whether {@code oliviadb profile check} should run before deployment. */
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
