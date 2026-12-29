// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import liquibase.change.AbstractChange;
import liquibase.change.ChangeMetaData;
import liquibase.change.CheckSum;
import liquibase.change.DatabaseChange;
import liquibase.change.DatabaseChangeProperty;
import liquibase.database.Database;
import liquibase.exception.UnexpectedLiquibaseException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.Resource;
import liquibase.resource.ResourceAccessor;
import liquibase.serializer.LiquibaseSerializable;
import liquibase.statement.SqlStatement;

/**
 * Liquibase custom change type that plans and deploys an OliviaDB {@code .olv} schema file.
 *
 * <p>Plans the candidate schema against the currently deployed schema first ({@code oliviadb schema
 * plan NEW --against OLD --json}) and refuses incompatible (breaking) changes unless {@code
 * allowBreaking="true"} is explicitly set.
 *
 * <p>XML example (using Liquibase's standard extension namespace {@code
 * http://www.liquibase.org/xml/ns/dbchangelog-ext}):
 *
 * <pre>{@code
 * <ext:deploySchema path="schemas/bank-v2.olv" relativeToChangelogFile="true"/>
 * }</pre>
 */
@DatabaseChange(
        name = "deploySchema",
        description = "Validate, plan, and deploy an OliviaDB .olv schema (refuses breaking changes by default)",
        priority = ChangeMetaData.PRIORITY_DEFAULT)
public class DeploySchemaChange extends AbstractChange {
    private String path;
    private Boolean relativeToChangelogFile;
    private String schema;
    private Boolean allowBreaking;
    private Boolean checkProfiles;

    /** Returns the path to the {@code .olv} schema file. */
    @DatabaseChangeProperty(
            description = "Path to the .olv schema file, resolved via Liquibase's ResourceAccessor",
            exampleValue = "schemas/bank-v2.olv",
            requiredForDatabase = "none")
    public String getPath() {
        return path;
    }

    /** Sets the path to the {@code .olv} schema file. */
    public void setPath(String path) {
        this.path = path;
    }

    /** Returns whether {@link #getPath()} is resolved relative to the changelog file. */
    @DatabaseChangeProperty(
            description = "Resolve path relative to the changelog file containing this changeset",
            requiredForDatabase = "none")
    public Boolean getRelativeToChangelogFile() {
        return relativeToChangelogFile;
    }

    /** Sets whether {@link #getPath()} is resolved relative to the changelog file. */
    public void setRelativeToChangelogFile(Boolean relativeToChangelogFile) {
        this.relativeToChangelogFile = relativeToChangelogFile;
    }

    /** Returns inline {@code .olv} schema text when specified instead of {@link #getPath()}. */
    @DatabaseChangeProperty(
            description = "Inline .olv schema text (alternative to path)",
            serializationType = LiquibaseSerializable.SerializationType.DIRECT_VALUE,
            requiredForDatabase = "none")
    public String getSchema() {
        return schema;
    }

    /** Sets inline {@code .olv} schema text. */
    public void setSchema(String schema) {
        this.schema = schema;
    }

    /** Returns whether changes flagged as breaking by {@code oliviadb schema plan} are allowed (default {@code false}). */
    @DatabaseChangeProperty(
            description = "Allow changes that oliviadb schema plan flags as breaking (default false)",
            exampleValue = "false",
            requiredForDatabase = "none")
    public Boolean getAllowBreaking() {
        return allowBreaking;
    }

    /** Sets whether breaking schema changes are permitted. */
    public void setAllowBreaking(Boolean allowBreaking) {
        this.allowBreaking = allowBreaking;
    }

    /** Returns whether {@code oliviadb profile check} is also run before deployment (default {@code false}). */
    @DatabaseChangeProperty(
            description = "Also run oliviadb profile check before deploying (default false)",
            exampleValue = "false",
            requiredForDatabase = "none")
    public Boolean getCheckProfiles() {
        return checkProfiles;
    }

    /** Sets whether {@code oliviadb profile check} is run before deployment. */
    public void setCheckProfiles(Boolean checkProfiles) {
        this.checkProfiles = checkProfiles;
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
            errors.addError("deploySchema is only supported on OliviaDB (got " + database.getDisplayName() + ")");
            return errors;
        }
        boolean hasPath = path != null && !path.isBlank();
        boolean hasInline = schema != null && !schema.isBlank();
        if (!hasPath && !hasInline) {
            errors.addError("deploySchema requires either 'path' (an .olv resource) or inline 'schema' text");
        } else if (hasPath && hasInline) {
            errors.addError("deploySchema accepts either 'path' or inline 'schema', not both");
        }
        return errors;
    }

    @Override
    public CheckSum generateCheckSum() {
        try {
            String resolved = resolveSchemaText();
            String payload = "deploySchema:"
                    + Boolean.TRUE.equals(allowBreaking)
                    + ":"
                    + Boolean.TRUE.equals(checkProfiles)
                    + "\n"
                    + resolved.replace("\r\n", "\n").trim();
            return CheckSum.compute(payload);
        } catch (IOException | RuntimeException e) {
            return super.generateCheckSum();
        }
    }

    @Override
    public SqlStatement[] generateStatements(Database database) {
        String text;
        try {
            text = resolveSchemaText();
        } catch (IOException e) {
            throw new UnexpectedLiquibaseException(
                    "Could not read OliviaDB schema '" + path + "': " + e.getMessage(), e);
        }
        String desc = (path != null && !path.isBlank()) ? path : "inline";
        String csId = getChangeSet() == null ? null : getChangeSet().getId();
        return new SqlStatement[] {
            new DeploySchemaStatement(
                    text, desc, csId, Boolean.TRUE.equals(allowBreaking), Boolean.TRUE.equals(checkProfiles))
        };
    }

    /** Rollback is refused: A deployed schema is not undone automatically: write a new changeset with the schema you want. */
    @Override
    public boolean supportsRollback(liquibase.database.Database database) {
        return false;
    }

    @Override
    public String getConfirmationMessage() {
        String target = (path != null && !path.isBlank()) ? path : "inline schema";
        return "Deployed OliviaDB schema " + target;
    }

    private String resolveSchemaText() throws IOException {
        if (schema != null && !schema.isBlank()) {
            return schema;
        }
        if (path == null || path.isBlank()) {
            throw new IOException("neither 'path' nor 'schema' is set");
        }
        ResourceAccessor accessor = getResourceAccessor();
        if (accessor == null) {
            throw new IOException("ResourceAccessor is not set on DeploySchemaChange");
        }
        Resource resource = openResource(accessor, path);
        if (resource == null || !resource.exists()) {
            throw new IOException("schema resource not found: " + path);
        }
        try (InputStream in = resource.openInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Resource openResource(ResourceAccessor accessor, String resourcePath) throws IOException {
        if (Boolean.TRUE.equals(relativeToChangelogFile) && getChangeSet() != null) {
            String changeLogPath = getChangeSet().getFilePath();
            if (changeLogPath != null && !changeLogPath.isBlank()) {
                Resource base = accessor.get(changeLogPath);
                if (base != null) {
                    return base.resolveSibling(resourcePath);
                }
            }
        }
        return accessor.get(resourcePath);
    }
}
