// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import liquibase.Scope;
import liquibase.changelog.ChangeLogHistoryServiceFactory;
import liquibase.database.Database;
import liquibase.exception.DatabaseException;
import liquibase.executor.AbstractExecutor;
import liquibase.logging.Logger;
import liquibase.servicelocator.PrioritizedService;
import liquibase.sql.visitor.SqlVisitor;
import liquibase.statement.SqlStatement;
import liquibase.statement.core.TagDatabaseStatement;

/**
 * Liquibase {@link liquibase.executor.Executor} for {@link OliviaDbDatabase}.
 *
 * <p>Registered under name {@code "jdbc"} at {@link PrioritizedService#PRIORITY_DATABASE} so
 * {@link liquibase.database.AbstractJdbcDatabase#executeStatements} routes OliviaDB statements here
 * rather than attempting JDBC execution.
 */
public class OliviaDbExecutor extends AbstractExecutor {
    static final String SCHEMA_KEY = "current";
    private static final Pattern SCHEMA_HEADER =
            Pattern.compile("(?m)^\\s*schema\\s+([^\\s]+)\\s+version\\s+(\\d+)\\b");
    private static final Logger LOG = Scope.getCurrentScope().getLog(OliviaDbExecutor.class);

    @Override
    public String getName() {
        return "jdbc";
    }

    @Override
    public int getPriority() {
        return PrioritizedService.PRIORITY_DATABASE;
    }

    @Override
    public boolean supports(Database database) {
        return database instanceof OliviaDbDatabase;
    }

    @Override
    public boolean updatesDatabase() {
        return true;
    }

    @Override
    public void execute(SqlStatement sql) throws DatabaseException {
        execute(sql, List.of());
    }

    @Override
    public void execute(SqlStatement sql, List<SqlVisitor> sqlVisitors) throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        if (sql instanceof DeploySchemaStatement stmt) {
            executeDeploySchema(db, stmt);
        } else if (sql instanceof BackfillStatement stmt) {
            executeBackfill(db, stmt);
        } else if (sql instanceof TagDatabaseStatement stmt) {
            ChangeLogHistoryServiceFactory.getInstance().getChangeLogService(db).tag(stmt.getTag());
        } else {
            throw new DatabaseException("OliviaDbExecutor does not support statement "
                    + (sql == null ? "null" : sql.getClass().getSimpleName())
                    + "; use deploySchema or backfillField");
        }
    }

    private void executeDeploySchema(OliviaDbDatabase db, DeploySchemaStatement stmt) throws DatabaseException {
        SchemaDeployer deployer = db.schemaDeployer();
        if (deployer == null) {
            throw new DatabaseException("Cannot execute deploySchema ("
                    + stmt.sourceDescription()
                    + "): no SchemaDeployer configured on OliviaDbConnection (supply store, schemaFile,"
                    + " or a custom SchemaDeployer)");
        }
        OliviaDbClient client = db.client();
        List<String> schemaNs = db.namespace(OliviaDbChangeLogHistoryService.SCHEMA_SUB_NAMESPACE);
        String previousSchema = null;
        try {
            JsonNode current = client.stateGet(schemaNs, SCHEMA_KEY);
            if (current != null) {
                JsonNode src = current.path("value").get("source");
                if (src != null && src.isTextual()) {
                    previousSchema = src.asText();
                }
            }
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to read deployed schema baseline from OliviaDB: " + e.getMessage(), e);
        }

        SchemaDeployer.SchemaPlanResult result;
        try {
            result = deployer.deploy(stmt.schemaText(), previousSchema, stmt.allowBreaking(), stmt.checkProfiles());
        } catch (SchemaDeployer.SchemaDeploymentException e) {
            throw new DatabaseException(e.getMessage(), e);
        }

        try {
            Map<String, Object> record = new LinkedHashMap<>();
            Matcher m = SCHEMA_HEADER.matcher(stmt.schemaText());
            if (m.find()) {
                record.put("name", m.group(1));
                record.put("version", Long.parseLong(m.group(2)));
            }
            record.put("sha256", sha256Hex(stmt.schemaText()));
            record.put("source", stmt.schemaText());
            record.put("sourceDescription", stmt.sourceDescription());
            record.put("deployedAt", System.currentTimeMillis());
            record.put("changeSetId", stmt.changeSetId());
            record.put("allowBreaking", stmt.allowBreaking());
            record.put("breaking", result.breaking());
            client.statePut(schemaNs, SCHEMA_KEY, record, null, null);
        } catch (RuntimeException e) {
            throw new DatabaseException(
                    "Schema was deployed, but recording its baseline in OliviaDB failed: " + e.getMessage(), e);
        }
        LOG.info("Deployed OliviaDB schema " + stmt.sourceDescription());
    }

    private void executeBackfill(OliviaDbDatabase db, BackfillStatement stmt) throws DatabaseException {
        BackfillRunner runner = new BackfillRunner(db.client(), db.afterBackfillCheckpoint());
        try {
            BackfillRunner.Report report = runner.run(stmt.step(), stmt.options());
            LOG.info("OliviaDB backfill "
                    + report.step()
                    + " ("
                    + report.status()
                    + "): examined="
                    + report.examined()
                    + ", copied="
                    + report.copied()
                    + ", skipped="
                    + report.skipped()
                    + ", conflicts="
                    + report.conflicts());
        } catch (BackfillRunner.BackfillException e) {
            throw new DatabaseException(e.getMessage(), e);
        }
    }

    @Override
    public <T> T queryForObject(SqlStatement sql, Class<T> requiredType) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public <T> T queryForObject(SqlStatement sql, Class<T> requiredType, List<SqlVisitor> sqlVisitors)
            throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public long queryForLong(SqlStatement sql) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public long queryForLong(SqlStatement sql, List<SqlVisitor> sqlVisitors) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public int queryForInt(SqlStatement sql) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public int queryForInt(SqlStatement sql, List<SqlVisitor> sqlVisitors) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public List queryForList(SqlStatement sql, Class elementType) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public List queryForList(SqlStatement sql, Class elementType, List<SqlVisitor> sqlVisitors)
            throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public List<Map<String, ?>> queryForList(SqlStatement sql) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public List<Map<String, ?>> queryForList(SqlStatement sql, List<SqlVisitor> sqlVisitors) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public int update(SqlStatement sql) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public int update(SqlStatement sql, List<SqlVisitor> sqlVisitors) throws DatabaseException {
        throw unsupportedSql(sql);
    }

    @Override
    public void comment(String message) {
        LOG.fine("OliviaDB changelog comment: " + message);
    }

    private OliviaDbDatabase requireDatabase() throws DatabaseException {
        if (database instanceof OliviaDbDatabase db) {
            return db;
        }
        throw new DatabaseException("OliviaDbExecutor requires an OliviaDbDatabase");
    }

    private static DatabaseException unsupportedSql(SqlStatement sql) {
        return new DatabaseException("SQL queries and updates are not supported on OliviaDB ("
                + (sql == null ? "null" : sql.getClass().getSimpleName())
                + "); use deploySchema or backfillField");
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
