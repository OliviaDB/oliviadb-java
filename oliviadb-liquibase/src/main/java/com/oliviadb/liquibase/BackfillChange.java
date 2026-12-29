// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import liquibase.change.AbstractChange;
import liquibase.change.ChangeMetaData;
import liquibase.change.DatabaseChange;
import liquibase.change.DatabaseChangeProperty;
import liquibase.database.Database;
import liquibase.exception.ValidationErrors;
import liquibase.statement.SqlStatement;

/**
 * Liquibase custom change type that runs a guarded, resumable field backfill on OliviaDB,
 * equivalent to {@code oliviadb migrate} ({@code docs/migrations.md}).
 *
 * <p>XML example (using Liquibase's standard extension namespace {@code
 * http://www.liquibase.org/xml/ns/dbchangelog-ext}):
 *
 * <pre>{@code
 * <ext:backfillField type="Customer/Account" from="balance" to="balance_v2" onlyDefault="true"/>
 * }</pre>
 */
@DatabaseChange(
        name = "backfillField",
        description =
                "Copy an OliviaDB field to a new field using guarded transactions (equivalent to oliviadb migrate)",
        priority = ChangeMetaData.PRIORITY_DEFAULT)
public class BackfillChange extends AbstractChange {
    private String type;
    private String from;
    private String to;
    private Boolean onlyDefault;
    private String stepName;
    private Integer pageSize;
    private Integer concurrency;
    private Integer maxContentionRetries;
    private Boolean dryRun;

    /** Returns the aggregate or child type path to walk (e.g. {@code Customer/Account}). */
    @DatabaseChangeProperty(
            description = "Aggregate or child type path to walk (e.g. Customer/Account)",
            exampleValue = "Customer/Account",
            requiredForDatabase = "all")
    public String getType() {
        return type;
    }

    /** Sets the aggregate or child type path to walk. */
    public void setType(String type) {
        this.type = type;
    }

    /** Returns the source field name read and guarded with a check precondition. */
    @DatabaseChangeProperty(
            description = "Source field name to read and guard with a check precondition",
            exampleValue = "balance",
            requiredForDatabase = "all")
    public String getFrom() {
        return from;
    }

    /** Sets the source field name to copy from. */
    public void setFrom(String from) {
        this.from = from;
    }

    /** Returns the destination field name to populate. */
    @DatabaseChangeProperty(
            description = "Destination field name to populate",
            exampleValue = "balance_v2",
            requiredForDatabase = "all")
    public String getTo() {
        return to;
    }

    /** Sets the destination field name to populate. */
    public void setTo(String to) {
        this.to = to;
    }

    /** Returns whether only nodes whose destination field holds its default value are updated. */
    @DatabaseChangeProperty(
            description =
                    "Only copy into nodes whose destination field still holds its type default (where TO = default)",
            exampleValue = "true",
            requiredForDatabase = "none")
    public Boolean getOnlyDefault() {
        return onlyDefault;
    }

    /** Sets whether to guard writes with {@code where to = default}. */
    public void setOnlyDefault(Boolean onlyDefault) {
        this.onlyDefault = onlyDefault;
    }

    /** Returns the checkpoint step name stored under agent state {@code ["migrations"]}, or {@code null} to default to the changeset id. */
    @DatabaseChangeProperty(
            description =
                    "Step name recorded under agent-state namespace ['migrations'] (defaults to the changeset id)",
            exampleValue = "V001_balance_v2",
            requiredForDatabase = "none")
    public String getStepName() {
        return stepName;
    }

    /** Sets the checkpoint step name stored under {@code ["migrations"]}. */
    public void setStepName(String stepName) {
        this.stepName = stepName;
    }

    /** Returns the number of nodes read per listing page (1 to 1000, default 100). */
    @DatabaseChangeProperty(
            description = "Nodes read per listing page (1 to 1000, default 100)",
            exampleValue = "100",
            requiredForDatabase = "none")
    public Integer getPageSize() {
        return pageSize;
    }

    /** Sets the number of nodes read per listing page (1 to 1000). */
    public void setPageSize(Integer pageSize) {
        this.pageSize = pageSize;
    }

    /** Returns the number of nodes copied concurrently per page (1 to 64, default 1). */
    @DatabaseChangeProperty(
            description = "Nodes of one page copied concurrently (1 to 64, default 1)",
            exampleValue = "4",
            requiredForDatabase = "none")
    public Integer getConcurrency() {
        return concurrency;
    }

    /** Sets the number of nodes copied concurrently per page (1 to 64). */
    public void setConcurrency(Integer concurrency) {
        this.concurrency = concurrency;
    }

    /** Returns the maximum retry attempts per node on HTTP 412 contention (default 8). */
    @DatabaseChangeProperty(
            description = "Maximum retries per node when a concurrent writer changes 'from' (default 8)",
            exampleValue = "8",
            requiredForDatabase = "none")
    public Integer getMaxContentionRetries() {
        return maxContentionRetries;
    }

    /** Sets the maximum retry attempts per node on HTTP 412 contention. */
    public void setMaxContentionRetries(Integer maxContentionRetries) {
        this.maxContentionRetries = maxContentionRetries;
    }

    /** Returns whether to examine and count nodes without writing data or checkpoints (default {@code false}). */
    @DatabaseChangeProperty(
            description = "Examine nodes and count copies without writing data or checkpoints (default false)",
            exampleValue = "false",
            requiredForDatabase = "none")
    public Boolean getDryRun() {
        return dryRun;
    }

    /** Sets dry-run mode (examine without writing). */
    public void setDryRun(Boolean dryRun) {
        this.dryRun = dryRun;
    }

    @Override
    public boolean supports(Database database) {
        return database instanceof OliviaDbDatabase;
    }

    @Override
    public boolean generateStatementsVolatile(Database database) {
        return true;
    }

    @Override
    public ValidationErrors validate(Database database) {
        ValidationErrors errors = super.validate(database);
        if (!(database instanceof OliviaDbDatabase)) {
            errors.addError("backfillField is only supported on OliviaDB (got " + database.getDisplayName() + ")");
            return errors;
        }
        if (type != null && !type.isBlank()) {
            try {
                BackfillRunner.Step.parseTypePath(type);
            } catch (IllegalArgumentException e) {
                errors.addError(e.getMessage());
            }
        }
        if (from != null && to != null && !from.isBlank() && from.trim().equals(to.trim())) {
            errors.addError("backfillField 'from' and 'to' must name different fields");
        }
        if (pageSize != null && (pageSize < 1 || pageSize > 1000)) {
            errors.addError("backfillField 'pageSize' must be between 1 and 1000");
        }
        if (concurrency != null && (concurrency < 1 || concurrency > 64)) {
            errors.addError("backfillField 'concurrency' must be between 1 and 64");
        }
        if (maxContentionRetries != null && maxContentionRetries < 0) {
            errors.addError("backfillField 'maxContentionRetries' must be >= 0");
        }
        return errors;
    }

    @Override
    public SqlStatement[] generateStatements(Database database) {
        String effectiveStepName = resolveStepName();
        BackfillRunner.Step step =
                BackfillRunner.Step.of(effectiveStepName, type, from, to, Boolean.TRUE.equals(onlyDefault));
        BackfillRunner.Options opts = new BackfillRunner.Options(
                pageSize == null ? BackfillRunner.Options.DEFAULT_PAGE_SIZE : pageSize,
                concurrency == null ? BackfillRunner.Options.DEFAULT_CONCURRENCY : concurrency,
                maxContentionRetries == null ? BackfillRunner.Options.DEFAULT_CONTENTION_RETRIES : maxContentionRetries,
                Boolean.TRUE.equals(dryRun));
        return new SqlStatement[] {new BackfillStatement(step, opts)};
    }

    /** Rollback is refused: A copied field is not un-copied: write a new changeset. */
    @Override
    public boolean supportsRollback(liquibase.database.Database database) {
        return false;
    }

    @Override
    public String getConfirmationMessage() {
        return "Backfilled OliviaDB " + type + ": " + to + " = " + from;
    }

    private String resolveStepName() {
        if (stepName != null && !stepName.isBlank()) {
            return stepName.trim();
        }
        if (getChangeSet() != null
                && getChangeSet().getId() != null
                && !getChangeSet().getId().isBlank()) {
            return getChangeSet().getId().trim();
        }
        return type + "." + to;
    }
}
