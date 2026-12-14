// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.oliviadb.client.OliviaDbClient;
import java.util.ArrayList;
import java.util.List;
import liquibase.database.AbstractJdbcDatabase;
import liquibase.database.DatabaseConnection;
import liquibase.exception.DatabaseException;
import liquibase.servicelocator.PrioritizedService;

/**
 * Liquibase {@link liquibase.database.Database} implementation for OliviaDB.
 *
 * <p>Extends {@link AbstractJdbcDatabase} as recommended by Liquibase's Database extension API so
 * standard Liquibase commands ({@code update}, {@code status}, {@code history}, {@code tag}, {@code
 * clearCheckSums}, {@code listLocks}, {@code releaseLocks}) delegate cleanly to
 * {@link OliviaDbLockService}, {@link OliviaDbChangeLogHistoryService}, and
 * {@link OliviaDbExecutor}.
 */
public class OliviaDbDatabase extends AbstractJdbcDatabase {
    /** Short database name recognised in Liquibase {@code dbms="oliviadb"} attributes. */
    public static final String SHORT_NAME = "oliviadb";

    /** Product name reported by {@link OliviaDbConnection#getDatabaseProductName()}. */
    public static final String PRODUCT_NAME = "OliviaDB";

    private BackfillRunner.AfterCheckpoint afterBackfillCheckpoint;

    /** Zero-argument constructor required by Liquibase's {@link java.util.ServiceLoader}. */
    public OliviaDbDatabase() {}

    /** Convenience constructor that immediately attaches {@code connection}. */
    public OliviaDbDatabase(OliviaDbConnection connection) {
        setConnection(connection);
    }

    @Override
    public int getPriority() {
        return PrioritizedService.PRIORITY_DATABASE;
    }

    @Override
    public String getShortName() {
        return SHORT_NAME;
    }

    @Override
    protected String getDefaultDatabaseProductName() {
        return PRODUCT_NAME;
    }

    @Override
    public Integer getDefaultPort() {
        return 8443;
    }

    @Override
    public String getDefaultDriver(String url) {
        return url != null && url.startsWith(OliviaDbDriver.URL_PREFIX) ? OliviaDbDriver.class.getName() : null;
    }

    @Override
    public boolean isCorrectDatabaseImplementation(DatabaseConnection conn) {
        return conn instanceof OliviaDbConnection;
    }

    @Override
    public boolean requiresUsername() {
        return false;
    }

    @Override
    public boolean requiresPassword() {
        return false;
    }

    @Override
    public boolean getAutoCommitMode() {
        return true;
    }

    @Override
    public boolean supportsDDLInTransaction() {
        return false;
    }

    @Override
    public boolean supportsInitiallyDeferrableColumns() {
        return false;
    }

    @Override
    public boolean supportsTablespaces() {
        return false;
    }

    @Override
    public boolean supportsSequences() {
        return false;
    }

    @Override
    public boolean supportsCatalogs() {
        return false;
    }

    @Override
    public boolean supportsSchemas() {
        return false;
    }

    @Override
    public boolean supportsAutoIncrement() {
        return false;
    }

    @Override
    public boolean supportsDropTableCascadeConstraints() {
        return false;
    }

    @Override
    public boolean supportsRestrictForeignKeys() {
        return false;
    }

    @Override
    protected String getConnectionCatalogName() {
        return null;
    }

    @Override
    protected String getConnectionSchemaName() {
        return null;
    }

    @Override
    public String getCurrentDateTimeFunction() {
        return "CURRENT_TIMESTAMP";
    }

    @Override
    public void checkDatabaseConnection() throws DatabaseException {
        if (!(getConnection() instanceof OliviaDbConnection conn) || conn.isClosed()) {
            throw new DatabaseException("OliviaDB connection is not open");
        }
    }

    /** Returns the attached {@link OliviaDbConnection}. */
    public OliviaDbConnection oliviaConnection() throws DatabaseException {
        if (getConnection() instanceof OliviaDbConnection conn) {
            return conn;
        }
        throw new DatabaseException("OliviaDbDatabase requires an OliviaDbConnection, got: " + getConnection());
    }

    /** Returns the attached {@link OliviaDbClient}. */
    public OliviaDbClient client() throws DatabaseException {
        return oliviaConnection().client();
    }

    /** Returns the configured {@link SchemaDeployer}, or {@code null} if none is set. */
    public SchemaDeployer schemaDeployer() throws DatabaseException {
        return oliviaConnection().schemaDeployer();
    }

    /**
     * Returns the agent-state namespace path under the configured Liquibase prefix (default {@code
     * ["liquibase", suffix]}).
     */
    public List<String> namespace(String suffix) throws DatabaseException {
        List<String> base = oliviaConnection().namespacePrefix();
        if (getLiquibaseSchemaName() != null && !getLiquibaseSchemaName().isBlank()) {
            base = OliviaDbConnection.parseNamespace(getLiquibaseSchemaName());
        }
        List<String> full = new ArrayList<>(base.size() + 1);
        full.addAll(base);
        full.add(suffix);
        return List.copyOf(full);
    }

    /** Optional hook called after each backfill page checkpoint (primarily for crash-resume tests). */
    public BackfillRunner.AfterCheckpoint afterBackfillCheckpoint() {
        return afterBackfillCheckpoint;
    }

    /** Install a hook invoked after each backfill page checkpoint. */
    public void setAfterBackfillCheckpoint(BackfillRunner.AfterCheckpoint afterBackfillCheckpoint) {
        this.afterBackfillCheckpoint = afterBackfillCheckpoint;
    }
}
