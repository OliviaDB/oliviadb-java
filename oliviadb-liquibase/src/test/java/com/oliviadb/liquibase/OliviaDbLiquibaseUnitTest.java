// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import liquibase.database.core.H2Database;
import liquibase.exception.DatabaseException;
import liquibase.exception.ValidationErrors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OliviaDbLiquibaseUnitTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void driverAcceptsOnlyOliviaDbPrefixAndRejectsJdbcConnect() {
        OliviaDbDriver driver = new OliviaDbDriver();
        assertTrue(driver.acceptsURL("oliviadb:https://localhost:8443"));
        assertTrue(driver.acceptsURL("oliviadb:http://127.0.0.1:8080"));
        assertFalse(driver.acceptsURL("jdbc:postgresql://localhost/db"));
        assertFalse(driver.acceptsURL(null));
        assertThrows(
                SQLFeatureNotSupportedException.class,
                () -> driver.connect("oliviadb:https://localhost:8443", new Properties()));
        assertDoesNotThrow(() -> assertNull(driver.connect("jdbc:h2:mem:test", new Properties())));
    }

    /** Liquibase prints this with every error: the release of the library, not a constant (oliviadb#966). */
    @Test
    void productVersionIsTheReleaseOfTheLibrary() {
        String version = System.getProperty("project.version");
        OliviaDbConnection conn = new OliviaDbConnection();
        assertEquals(version, conn.getDatabaseProductVersion());
        assertTrue(version.startsWith(conn.getDatabaseMajorVersion() + "." + conn.getDatabaseMinorVersion() + "."));
    }

    /**
     * The extension is built against the last Liquibase under the Apache License 2.0, and the description
     * and the README say which: an update of the version alone (it happened) fails here.
     */
    @Test
    void theLiquibaseItIsBuiltAgainstIsTheOneItNames() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"));
        Matcher m = Pattern.compile("<liquibase.version>([^<]+)</liquibase.version>")
                .matcher(pom);
        assertTrue(m.find());
        String version = m.group(1);
        assertTrue(version.startsWith("4."), version);
        assertTrue(pom.contains("(built against Liquibase " + version + ")"), version);
        assertTrue(Files.readString(Path.of("README.md")).contains("Built against Liquibase " + version), version);
    }

    @Test
    void connectionValidatesUrlAndHidesCredentials() {
        OliviaDbConnection conn = new OliviaDbConnection();
        assertTrue(conn.supports("oliviadb:https://localhost:8443"));
        assertFalse(conn.supports("jdbc:h2:mem:test"));

        assertThrows(DatabaseException.class, () -> conn.open("oliviadb:", null, new Properties()));
        assertThrows(DatabaseException.class, () -> conn.open("oliviadb:ftp://example.com", null, new Properties()));

        Properties props = new Properties();
        props.setProperty("apiKey", "test-only-key");
        props.setProperty("namespace", "app/lb");
        assertDoesNotThrow(() -> conn.open("oliviadb:https://localhost:8443?apiKey=secret-in-query", null, props));
        assertEquals("oliviadb:https://localhost:8443?namespace=app/lb", conn.getVisibleUrl());
        assertFalse(conn.getVisibleUrl().contains("secret-in-query"));
        assertEquals(List.of("app", "lb"), conn.namespacePrefix());
        assertDoesNotThrow(conn::close);
    }

    @Test
    void deploySchemaChangeValidationChecksInputsAndDatabase() {
        OliviaDbDatabase oliviaDb = new OliviaDbDatabase();
        H2Database h2 = new H2Database();

        DeploySchemaChange change = new DeploySchemaChange();
        assertTrue(change.supports(oliviaDb));
        assertFalse(change.supports(h2));

        ValidationErrors nonOlivia = change.validate(h2);
        assertTrue(nonOlivia.hasErrors());

        ValidationErrors missingBoth = change.validate(oliviaDb);
        assertTrue(missingBoth.hasErrors());

        change.setPath("schemas/bank-v1.olv");
        change.setSchema("schema bank version 1");
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setSchema(null);
        assertFalse(change.validate(oliviaDb).hasErrors());
    }

    @Test
    void backfillChangeValidationChecksFieldsAndBounds() {
        OliviaDbDatabase oliviaDb = new OliviaDbDatabase();
        H2Database h2 = new H2Database();

        BackfillChange change = new BackfillChange();
        assertTrue(change.supports(oliviaDb));
        assertFalse(change.supports(h2));
        assertTrue(change.validate(h2).hasErrors());

        change.setType("Customer/*");
        change.setFrom("balance");
        change.setTo("balance_v2");
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setType("Customer/Account");
        change.setTo("balance");
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setTo("balance_v2");
        change.setPageSize(1001);
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setPageSize(100);
        change.setConcurrency(65);
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setConcurrency(4);
        change.setMaxContentionRetries(-1);
        assertTrue(change.validate(oliviaDb).hasErrors());

        change.setMaxContentionRetries(8);
        assertFalse(change.validate(oliviaDb).hasErrors());
    }

    @Test
    void unreadablePlanOutputFailsClosed() {
        assertThrows(SchemaDeployer.SchemaDeploymentException.class, () -> CliSchemaDeployer.parsePlanJson("", "x"));
        assertThrows(SchemaDeployer.SchemaDeploymentException.class, () -> CliSchemaDeployer.parsePlanJson("{}", "x"));
    }

    @Test
    void rollbackIsRefused() {
        assertFalse(new DeploySchemaChange().supportsRollback(new OliviaDbDatabase()));
        assertFalse(new BackfillChange().supportsRollback(new OliviaDbDatabase()));
    }

    @Test
    void cliSchemaDeployerParsesPlanJsonAndEnforcesAllowBreaking(@TempDir Path tempDir) throws Exception {
        String breakingJson = """
                {"breaking":true,"changes":[
                  {"what":"field Customer/Account.balance","change":"type change \\"decimal(18,2)\\" -> \\"int64\\" is not allowed","breaking":true,"warning":false},
                  {"what":"field Customer/Account.note","change":"added","breaking":false,"warning":true}
                ]}
                """;
        SchemaDeployer.SchemaPlanResult parsed = CliSchemaDeployer.parsePlanJson(breakingJson, breakingJson);
        assertTrue(parsed.breaking());
        assertEquals(1, parsed.breakingChanges().size());
        assertEquals(1, parsed.warnings().size());

        SchemaDeployer.SchemaDeploymentException refused = assertThrows(
                SchemaDeployer.SchemaDeploymentException.class, () -> CliSchemaDeployer.enforcePlan(parsed, false));
        assertTrue(refused.getMessage().contains("allowBreaking=true"));
        assertTrue(refused.getMessage().contains("Customer/Account.balance"));
        assertNotNull(refused.planResult());

        assertDoesNotThrow(() -> CliSchemaDeployer.enforcePlan(parsed, true));

        // Refuses to deploy silently if no deployment target is configured.
        CliSchemaDeployer noTarget = CliSchemaDeployer.builder().build();
        SchemaDeployer.SchemaDeploymentException missingTarget = assertThrows(
                SchemaDeployer.SchemaDeploymentException.class,
                () -> noTarget.deploy("schema x version 1", null, false, false));
        assertTrue(missingTarget.getMessage().contains("storeDir"));

        // With a mock CLI runner returning breaking plan: refused unless allowBreaking=true.
        Path outFile = tempDir.resolve("deployed.olv");
        CliSchemaDeployer deployer = CliSchemaDeployer.builder()
                .schemaFile(outFile)
                .cliRunner(args -> {
                    if ("check".equals(args.get(1))) {
                        return new CliSchemaDeployer.CliResult(0, "ok", "");
                    }
                    if ("plan".equals(args.get(1))) {
                        return new CliSchemaDeployer.CliResult(2, breakingJson, "");
                    }
                    return new CliSchemaDeployer.CliResult(0, "", "");
                })
                .build();
        assertThrows(
                SchemaDeployer.SchemaDeploymentException.class,
                () -> deployer.deploy("schema bank version 3", "schema bank version 2", false, false));
        assertFalse(outFile.toFile().exists());

        SchemaDeployer.SchemaPlanResult allowed =
                deployer.deploy("schema bank version 3", "schema bank version 2", true, false);
        assertTrue(allowed.breaking());
        assertTrue(outFile.toFile().exists());

        // OliviaDB 0.7 exits 3 for a breaking plan (its CHANGELOG, unified exit codes).
        CliSchemaDeployer unified = CliSchemaDeployer.builder()
                .schemaFile(tempDir.resolve("unified.olv"))
                .cliRunner(args -> new CliSchemaDeployer.CliResult(
                        "plan".equals(args.get(1)) ? 3 : 0, "plan".equals(args.get(1)) ? breakingJson : "ok", ""))
                .build();
        assertTrue(assertThrows(
                        SchemaDeployer.SchemaDeploymentException.class,
                        () -> unified.deploy("schema bank version 3", "schema bank version 2", false, false))
                .getMessage()
                .contains("allowBreaking=true"));
        assertTrue(unified.deploy("schema bank version 3", "schema bank version 2", true, false)
                .breaking());
    }

    @Test
    void backfillRunnerDecimalEqualityAndDefaultChecksMatchOliviaDbMigrate() throws Exception {
        assertTrue(BackfillRunner.equalValues(JSON.readTree("\"12.50\""), JSON.readTree("\"12.5000\"")));
        assertTrue(BackfillRunner.equalValues(JSON.readTree("\"-0.00\""), JSON.readTree("\"0\"")));
        assertTrue(BackfillRunner.equalValues(JSON.readTree("\"+0042.10\""), JSON.readTree("\"42.1\"")));
        assertFalse(BackfillRunner.equalValues(JSON.readTree("\"12.50\""), JSON.readTree("\"12.51\"")));
        assertFalse(BackfillRunner.equalValues(JSON.readTree("\"abc\""), JSON.readTree("\"def\"")));

        assertTrue(BackfillRunner.isDefault(JSON.readTree("null")));
        assertTrue(BackfillRunner.isDefault(JSON.readTree("false")));
        assertTrue(BackfillRunner.isDefault(JSON.readTree("0")));
        assertTrue(BackfillRunner.isDefault(JSON.readTree("\"\"")));
        assertTrue(BackfillRunner.isDefault(JSON.readTree("\"0.00\"")));
        assertTrue(BackfillRunner.isDefault(JSON.readTree("\"-0.0000\"")));
        assertFalse(BackfillRunner.isDefault(JSON.readTree("true")));
        assertFalse(BackfillRunner.isDefault(JSON.readTree("1")));
        assertFalse(BackfillRunner.isDefault(JSON.readTree("\"0.01\"")));
        assertFalse(BackfillRunner.isDefault(JSON.readTree("\"hello\"")));

        BackfillRunner.Step step =
                BackfillRunner.Step.of("V001_balance_v2", "Customer/Account", "balance", "balance_v2", true);
        assertEquals(List.of("Customer", "Account"), step.types());
        assertEquals(64, step.hash().length());
        assertEquals(
                "for Customer/Account set balance_v2 = balance where balance_v2 = default",
                BackfillRunner.Step.canonicalStatement(step.types(), step.from(), step.to(), step.onlyDefault()));
    }
}
