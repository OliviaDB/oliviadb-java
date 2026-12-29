// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.flyway;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.flywaydb.core.api.migration.Context;

/**
 * Deploys a {@code .olv} schema: validated and planned against the schema the previous deploy
 * recorded, refused when the plan has breaking changes (unless {@code allowBreaking}), deployed, and
 * recorded as the new baseline.
 *
 * <pre>{@code
 * Flyway.configure()
 *     .dataSource("jdbc:h2:./flyway-history", "sa", "")
 *     .javaMigrations(
 *         DeploySchemaMigration.fromResource("1", "bank schema", migrations, "/schemas/bank-v1.olv"),
 *         DeploySchemaMigration.fromResource("2", "add phone", migrations, "/schemas/bank-v2.olv"))
 *     .load()
 *     .migrate();
 * }</pre>
 */
public final class DeploySchemaMigration extends OliviaDbMigration {
    private final OliviaDbMigrations migrations;
    private final String schemaText;
    private final String source;
    private final boolean allowBreaking;
    private final boolean checkProfiles;

    /** Creates a Flyway migration deploying the given inline {@code .olv} schema text. */
    public DeploySchemaMigration(
            String version,
            String description,
            OliviaDbMigrations migrations,
            String schemaText,
            String source,
            boolean allowBreaking,
            boolean checkProfiles) {
        super(version, description);
        this.migrations = Objects.requireNonNull(migrations, "migrations");
        this.schemaText = Objects.requireNonNull(schemaText, "schemaText");
        this.source = source == null ? "inline" : source;
        this.allowBreaking = allowBreaking;
        this.checkProfiles = checkProfiles;
    }

    /** The schema is the class path resource {@code resource} (UTF-8); breaking changes are refused. */
    public static DeploySchemaMigration fromResource(
            String version, String description, OliviaDbMigrations migrations, String resource) {
        try (InputStream in = DeploySchemaMigration.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("schema resource not found: " + resource);
            }
            return new DeploySchemaMigration(
                    version,
                    description,
                    migrations,
                    new String(in.readAllBytes(), StandardCharsets.UTF_8),
                    resource,
                    false,
                    false);
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read schema resource " + resource + ": " + e.getMessage(), e);
        }
    }

    /** The same migration with breaking changes allowed (a deliberate, reviewed decision). */
    public DeploySchemaMigration allowingBreaking(String version, String description) {
        return new DeploySchemaMigration(version, description, migrations, schemaText, source, true, checkProfiles);
    }

    @Override
    protected String checksumText() {
        return "deploySchema:" + allowBreaking + ":" + checkProfiles + "\n" + schemaText;
    }

    @Override
    public void migrate(Context context) throws Exception {
        migrations.deploySchema(
                schemaText, source, getVersion().getVersion() + " " + getDescription(), allowBreaking, checkProfiles);
    }
}
