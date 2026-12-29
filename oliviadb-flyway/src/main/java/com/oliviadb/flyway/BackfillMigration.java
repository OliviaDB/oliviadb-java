// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.flyway;

import com.oliviadb.liquibase.BackfillRunner;
import java.util.Objects;
import org.flywaydb.core.api.migration.Context;

/**
 * Copies one field to another over every node of a type, guarded and resumable (the same runner as
 * {@code oliviadb migrate} and the Liquibase {@code backfillField}): each node's copy checks the old
 * field and updates the new one in one transaction, so a concurrent write is never overwritten; a
 * run that stops is continued from its checkpoint (agent state {@code ["migrations"]}), and a
 * step changed after it ran is refused.
 */
public final class BackfillMigration extends OliviaDbMigration {
    private final OliviaDbMigrations migrations;
    private final BackfillRunner.Step step;
    private final BackfillRunner.Options options;

    /**
     * Creates a resumable Flyway migration that copies field {@code from} to {@code to} across {@code typePath}.
     *
     * @param stepName the checkpoint's name in {@code ["migrations"]}; keep it unique and stable
     * @param typePath the node type, such as {@code Customer} or {@code Customer/Order}
     */
    public BackfillMigration(
            String version,
            String description,
            OliviaDbMigrations migrations,
            String stepName,
            String typePath,
            String from,
            String to,
            boolean onlyDefault) {
        super(version, description);
        this.migrations = Objects.requireNonNull(migrations, "migrations");
        this.step = BackfillRunner.Step.of(stepName, typePath, from, to, onlyDefault);
        this.options = BackfillRunner.Options.defaults();
    }

    @Override
    protected String checksumText() {
        return "backfill:" + step.name() + ":" + step.hash();
    }

    @Override
    public void migrate(Context context) throws Exception {
        // The runner throws when the step fails or was changed after it ran.
        BackfillRunner.Report report = migrations.backfill(step, options);
        System.getLogger(BackfillMigration.class.getName())
                .log(
                        System.Logger.Level.INFO,
                        "OliviaDB backfill " + report.step() + " (" + report.status() + "): copied=" + report.copied());
    }
}
