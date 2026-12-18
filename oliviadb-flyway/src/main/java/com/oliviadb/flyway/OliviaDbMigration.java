// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.flyway;

import java.util.Objects;
import java.util.zip.CRC32;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;

/**
 * A Flyway Java migration that acts on OliviaDB. Version and description are given, not read from
 * a class name, so migrations are values: register instances with {@code
 * Flyway.configure().javaMigrations(...)}. The checksum covers what the migration does, so a
 * schema or a backfill edited after it ran fails {@code validate} as an edited SQL file does.
 */
public abstract class OliviaDbMigration implements JavaMigration {
    private final MigrationVersion version;
    private final String description;

    protected OliviaDbMigration(String version, String description) {
        this.version = MigrationVersion.fromVersion(Objects.requireNonNull(version, "version"));
        this.description = Objects.requireNonNull(description, "description");
    }

    @Override
    public final MigrationVersion getVersion() {
        return version;
    }

    @Override
    public final String getDescription() {
        return description;
    }

    /** What the migration does, as text: the checksum is computed from it. */
    protected abstract String checksumText();

    @Override
    public final Integer getChecksum() {
        CRC32 crc = new CRC32();
        crc.update(checksumText().replace("\r\n", "\n").trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return (int) crc.getValue();
    }

    /** OliviaDB has no transaction that spans Flyway's JDBC one. */
    @Override
    public final boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public abstract void migrate(Context context) throws Exception;
}
