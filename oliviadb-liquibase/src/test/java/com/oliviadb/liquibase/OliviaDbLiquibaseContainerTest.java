// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.testcontainers.OliviaDbContainer;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import liquibase.Liquibase;
import liquibase.Scope;
import liquibase.changelog.ChangeLogHistoryService;
import liquibase.changelog.ChangeLogHistoryServiceFactory;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.changelog.FastCheckService;
import liquibase.changelog.RanChangeSet;
import liquibase.exception.LiquibaseException;
import liquibase.lockservice.LockServiceFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.images.builder.Transferable;

/**
 * End-to-end tests against a real OliviaDB server container ({@link OliviaDbContainer}), exercising:
 *
 * <ul>
 *   <li>{@code deploySchema} planning via the real {@code oliviadb schema plan --json} CLI,
 *       deploying compatible schema evolution via server restart, refusing breaking changes unless
 *       {@code allowBreaking="true"}, and always refusing invalid {@code .olv} files;
 *   <li>{@code backfillField} copying a field into a new field in pages with concurrency, honoring
 *       {@code onlyDefault="true"}, resuming after a simulated crash mid-run, and safely retrying
 *       on HTTP 412 when a concurrent writer modifies the source field;
 *   <li>Liquibase changelog lock and history persisted in OliviaDB agent state across restarts;
 *   <li>the minimal YAML changelog example from {@code oliviadb-liquibase/README.md}.
 * </ul>
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_IMAGE", matches = ".+")
class OliviaDbLiquibaseContainerTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static OliviaDbContainer newBankContainer() {
        return new OliviaDbContainer(System.getenv("OLIVIADB_IMAGE"))
                .withSchema(Path.of("src/test/resources/schemas/bank-v1.olv"))
                .withKey("migrator", Map.of());
    }

    /**
     * SchemaDeployer that runs {@code oliviadb schema check}, {@code profile check}, and {@code
     * schema plan --json} inside the running container, and deploys either by restarting the
     * container ({@code restartContainer == true}) or writing {@code outFile}.
     */
    private static SchemaDeployer containerDeployer(
            OliviaDbContainer container, Path workDir, boolean restartContainer, Path outFile) {
        return (newSchema, previousSchema, allowBreaking, checkProfiles) -> {
            try {
                container.copyFileToContainer(
                        Transferable.of(newSchema.getBytes(StandardCharsets.UTF_8), 0644), "/tmp/candidate.olv");
                ExecResult check = container.cli("schema", "check", "/tmp/candidate.olv");
                if (check.getExitCode() != 0) {
                    throw new SchemaDeployer.SchemaDeploymentException("oliviadb schema check failed (exit "
                            + check.getExitCode()
                            + "): "
                            + check.getStdout()
                            + check.getStderr());
                }
                if (checkProfiles) {
                    ExecResult pcheck = container.cli("profile", "check", "/tmp/candidate.olv");
                    if (pcheck.getExitCode() != 0) {
                        throw new SchemaDeployer.SchemaDeploymentException("oliviadb profile check failed (exit "
                                + pcheck.getExitCode()
                                + "): "
                                + pcheck.getStdout()
                                + pcheck.getStderr());
                    }
                }
                SchemaDeployer.SchemaPlanResult planResult = new SchemaDeployer.SchemaPlanResult(false, List.of(), "");
                if (previousSchema != null && !previousSchema.isBlank()) {
                    container.copyFileToContainer(
                            Transferable.of(previousSchema.getBytes(StandardCharsets.UTF_8), 0644),
                            "/tmp/previous.olv");
                    ExecResult plan = container.cli(
                            "schema", "plan", "/tmp/candidate.olv", "--against", "/tmp/previous.olv", "--json");
                    if (plan.getExitCode() != 0 && plan.getExitCode() != 2 && plan.getExitCode() != 3) {
                        throw new SchemaDeployer.SchemaDeploymentException("oliviadb schema plan failed (exit "
                                + plan.getExitCode()
                                + "): "
                                + plan.getStdout()
                                + plan.getStderr());
                    }
                    planResult = CliSchemaDeployer.parsePlanJson(plan.getStdout(), plan.getStdout() + plan.getStderr());
                    CliSchemaDeployer.enforcePlan(planResult, allowBreaking);
                }

                Path staged = outFile != null ? outFile : workDir.resolve("deployed.olv");
                Files.writeString(staged, newSchema, StandardCharsets.UTF_8);
                if (restartContainer) {
                    container.restartWith(staged);
                }
                return planResult;
            } catch (IOException e) {
                throw new SchemaDeployer.SchemaDeploymentException("Failed to stage schema: " + e.getMessage(), e);
            }
        };
    }

    private static void seedAccounts(OliviaDbClient client) {
        insertCustomer(client, "c1", "Ada");
        insertAccount(client, "c1", "a1", "10.50");
        insertAccount(client, "c1", "a2", "25.00");
        insertAccount(client, "c1", "a3", "100.75");

        insertCustomer(client, "c2", "Grace");
        insertAccount(client, "c2", "b1", "42.10");
        insertAccount(client, "c2", "b2", "0.00");
    }

    private static void insertCustomer(OliviaDbClient client, String id, String name) {
        client.request("POST", "/v1/aggregates/Customer/" + id, Map.of("fields", Map.of("name", name)));
    }

    private static void insertAccount(OliviaDbClient client, String customerId, String number, String balance) {
        client.request(
                "POST",
                "/v1/aggregates/Customer/" + customerId + "/Account/" + number,
                Map.of("fields", Map.of("balance", balance)));
    }

    private static JsonNode getAccount(OliviaDbClient client, String customerId, String number) {
        return client.request("GET", "/v1/aggregates/Customer/" + customerId + "/Account/" + number, null);
    }

    @Test
    void endToEndDeploySchemaBackfillBreakingRefusalAndAllowBreaking(@TempDir Path tempDir) throws Exception {
        try (OliviaDbContainer container = newBankContainer()) {
            container.start();
            try (OliviaDbClient client = container.http("migrator")) {
                seedAccounts(client);

                // 1. Deploy v1 baseline (no restart needed since container already started with v1).
                try (Liquibase lb = new Liquibase(
                        "changelogs/changelog-v1.xml",
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(
                                client, container.httpUri(), containerDeployer(container, tempDir, false, null))))) {
                    lb.update();
                }

                // 2. Evolve schema to v2 (adds balance_v2, restarts real container) and backfill accounts.
                try (Liquibase lb = new Liquibase(
                        "changelogs/changelog-e2e.xml",
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(
                                client, container.httpUri(), containerDeployer(container, tempDir, true, null))))) {
                    lb.update();
                    // Re-running is completely idempotent.
                    lb.update();
                }

                // Verify all 5 accounts were backfilled accurately (scale widened from 2 to 4).
                assertEquals(
                        "10.5000",
                        getAccount(client, "c1", "a1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "25.0000",
                        getAccount(client, "c1", "a2")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "100.7500",
                        getAccount(client, "c1", "a3")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "42.1000",
                        getAccount(client, "c2", "b1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "0.0000",
                        getAccount(client, "c2", "b2")
                                .path("fields")
                                .path("balance_v2")
                                .asText());

                // Verify backfill record in agent-state namespace ["migrations"] (same as oliviadb migrate).
                JsonNode migRec = client.stateGet(BackfillRunner.MIGRATIONS_NAMESPACE, "V001_balance_v2");
                assertNotNull(migRec);
                assertEquals("done", migRec.path("value").path("status").asText());
                assertEquals(5L, migRec.path("value").path("examined").asLong());
                assertEquals(4L, migRec.path("value").path("copied").asLong());
                assertEquals(1L, migRec.path("value").path("skipped").asLong());

                // Verify Liquibase history persisted across the server restart on a fresh Database handle!
                OliviaDbDatabase inspectDb = new OliviaDbDatabase(new OliviaDbConnection(client, container.httpUri()));
                ChangeLogHistoryService history =
                        ChangeLogHistoryServiceFactory.getInstance().getChangeLogService(inspectDb);
                List<RanChangeSet> ran = history.getRanChangeSets();
                assertEquals(3, ran.size());
                assertEquals("001-deploy-v1", ran.get(0).getId());
                assertEquals("002-deploy-v2", ran.get(1).getId());
                assertEquals("003-backfill-balance-v2", ran.get(2).getId());
                assertEquals(
                        0,
                        LockServiceFactory.getInstance()
                                .getLockService(inspectDb)
                                .listLocks()
                                .length);

                // 3. Incompatible schema v3 MUST be refused when allowBreaking is false (default).
                // Clear Liquibase's in-JVM FastCheckService cache before re-reading the evolved changelog.
                Scope.getCurrentScope().getSingleton(FastCheckService.class).clearCache();
                Path breakingOut = tempDir.resolve("breaking.olv");
                try (Liquibase lb = new Liquibase(
                        "changelogs/changelog-breaking-refused.xml",
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(
                                client,
                                container.httpUri(),
                                containerDeployer(container, tempDir, false, breakingOut))))) {
                    LiquibaseException ex = assertThrows(LiquibaseException.class, lb::update);
                    assertTrue(
                            ex.getMessage().contains("Refusing incompatible OliviaDB schema change"), ex.getMessage());
                    assertTrue(ex.getMessage().contains("balance"), ex.getMessage());
                }
                assertFalse(Files.exists(breakingOut));
                assertEquals(
                        0,
                        LockServiceFactory.getInstance()
                                .getLockService(inspectDb)
                                .listLocks()
                                .length);
                history.reset();
                assertEquals(3, history.getRanChangeSets().size());

                // 4. Invalid .olv syntax is ALWAYS refused even when allowBreaking="true".
                DatabaseChangeLog invalidCl = new DatabaseChangeLog("invalid-cl");
                ChangeSet invalidCs =
                        new ChangeSet("bad-1", "oliviadb", false, false, "invalid-cl", null, null, invalidCl);
                DeploySchemaChange badChange = new DeploySchemaChange();
                badChange.setPath("schemas/bank-invalid.olv");
                badChange.setAllowBreaking(true);
                invalidCs.addChange(badChange);
                invalidCl.addChangeSet(invalidCs);
                try (Liquibase lb = new Liquibase(
                        invalidCl,
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(
                                client,
                                container.httpUri(),
                                containerDeployer(container, tempDir, false, breakingOut))))) {
                    LiquibaseException ex = assertThrows(LiquibaseException.class, lb::update);
                    assertTrue(ex.getMessage().contains("schema check failed"), ex.getMessage());
                }

                // 5. Explicit allowBreaking="true" allows the breaking schema change to be deployed.
                Scope.getCurrentScope().getSingleton(FastCheckService.class).clearCache();
                try (Liquibase lb = new Liquibase(
                        "changelogs/changelog-breaking-allowed.xml",
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(
                                client,
                                container.httpUri(),
                                containerDeployer(container, tempDir, false, breakingOut))))) {
                    lb.update();
                }
                assertTrue(Files.exists(breakingOut));
                history.reset();
                assertEquals(4, history.getRanChangeSets().size());
                assertEquals(
                        "004-deploy-v3-allowed",
                        history.getRanChangeSets().get(3).getId());
                JsonNode schemaDoc = client.stateGet(inspectDb.namespace("schema"), OliviaDbExecutor.SCHEMA_KEY);
                assertEquals(3L, schemaDoc.path("value").path("version").asLong());
                assertTrue(schemaDoc.path("value").path("allowBreaking").asBoolean());
            }
        }
    }

    @Test
    void backfillResumesAfterCrashAndPreservesNonDefaultValues(@TempDir Path tempDir) throws Exception {
        try (OliviaDbContainer container = newBankContainer()) {
            container.start();
            try (OliviaDbClient client = container.http("migrator")) {
                seedAccounts(client);
            }
            container.restartWith(Path.of("src/test/resources/schemas/bank-v2.olv"));

            try (OliviaDbClient client = container.http("migrator")) {
                // Pre-populate c1/a2 with a non-default balance_v2: onlyDefault=true must leave it untouched.
                client.request(
                        "POST",
                        "/v1/txn",
                        Map.of(
                                "ops",
                                List.of(Map.of(
                                        "op",
                                        "update",
                                        "path",
                                        "Customer/c1/Account/a2",
                                        "fields",
                                        Map.of("balance_v2", "999.9900")))));

                // Simulate a crash right after checkpoint 1 (first page of 2 accounts done).
                DatabaseChangeLog cl = new DatabaseChangeLog("resume-test");
                ChangeSet cs = new ChangeSet("resume-1", "oliviadb", false, false, "resume-test", null, null, cl);
                BackfillChange bf = new BackfillChange();
                bf.setType("Customer/Account");
                bf.setFrom("balance");
                bf.setTo("balance_v2");
                bf.setOnlyDefault(true);
                bf.setStepName("V002_resume_test");
                bf.setPageSize(2);
                bf.setConcurrency(1);
                cs.addChange(bf);
                cl.addChangeSet(cs);

                OliviaDbDatabase db1 = new OliviaDbDatabase(new OliviaDbConnection(client, container.httpUri()));
                db1.setAfterBackfillCheckpoint(n -> {
                    if (n == 1) {
                        throw new BackfillRunner.BackfillException("simulated crash after page 1");
                    }
                });
                try (Liquibase lb = new Liquibase(cl, new ClassLoaderResourceAccessor(), db1)) {
                    LiquibaseException crashed = assertThrows(LiquibaseException.class, lb::update);
                    assertTrue(crashed.getMessage().contains("simulated crash after page 1"), crashed.getMessage());
                }

                // Checkpoint must be persisted as "running" with a cursor, and changeset NOT marked ran.
                JsonNode running = client.stateGet(BackfillRunner.MIGRATIONS_NAMESPACE, "V002_resume_test");
                assertNotNull(running);
                assertEquals("running", running.path("value").path("status").asText());
                assertEquals(
                        "Customer/c1/Account/a2",
                        running.path("value").path("cursor").asText());
                assertEquals(2L, running.path("value").path("examined").asLong());
                OliviaDbDatabase inspectDb = new OliviaDbDatabase(new OliviaDbConnection(client, container.httpUri()));
                ChangeLogHistoryService history =
                        ChangeLogHistoryServiceFactory.getInstance().getChangeLogService(inspectDb);
                assertTrue(history.getRanChangeSets().isEmpty());
                assertEquals(
                        0,
                        LockServiceFactory.getInstance()
                                .getLockService(inspectDb)
                                .listLocks()
                                .length);

                // Re-run Liquibase on a fresh Database handle -> resumes after c1/a2 and finishes cleanly.
                OliviaDbDatabase db2 = new OliviaDbDatabase(new OliviaDbConnection(client, container.httpUri()));
                try (Liquibase lb = new Liquibase(cl, new ClassLoaderResourceAccessor(), db2)) {
                    lb.update();
                }

                JsonNode done = client.stateGet(BackfillRunner.MIGRATIONS_NAMESPACE, "V002_resume_test");
                assertEquals("done", done.path("value").path("status").asText());
                assertEquals(5L, done.path("value").path("examined").asLong());
                assertEquals(3L, done.path("value").path("copied").asLong());
                assertEquals(2L, done.path("value").path("skipped").asLong());

                // c1/a2 kept its pre-existing non-default balance_v2; all others got copied.
                assertEquals(
                        "10.5000",
                        getAccount(client, "c1", "a1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "999.9900",
                        getAccount(client, "c1", "a2")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "100.7500",
                        getAccount(client, "c1", "a3")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "42.1000",
                        getAccount(client, "c2", "b1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "0.0000",
                        getAccount(client, "c2", "b2")
                                .path("fields")
                                .path("balance_v2")
                                .asText());

                history.reset();
                assertEquals(1, history.getRanChangeSets().size());
            }
        }
    }

    @Test
    void backfillRetriesOn412WhenConcurrentWriterModifiesSourceField() throws Exception {
        try (OliviaDbContainer container = newBankContainer()) {
            container.start();
            try (OliviaDbClient client = container.http("migrator")) {
                insertCustomer(client, "c1", "Ada");
                insertAccount(client, "c1", "a1", "10.00");
            }
            container.restartWith(Path.of("src/test/resources/schemas/bank-v2.olv"));

            try (OliviaDbClient realClient = container.http("migrator")) {

                // Deterministic proxy to the real server: right before the backfill's first POST /v1/txn,
                // a concurrent writer updates Customer/c1/Account/a1 balance to 99.50 on the real server,
                // so the real server returns HTTP 412 naming field "balance".
                AtomicBoolean injected = new AtomicBoolean(false);
                HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                proxy.createContext("/", ex -> {
                    String method = ex.getRequestMethod();
                    String pathAndQuery = ex.getRequestURI().getRawPath()
                            + (ex.getRequestURI().getRawQuery() == null
                                    ? ""
                                    : "?" + ex.getRequestURI().getRawQuery());
                    byte[] reqBytes = ex.getRequestBody().readAllBytes();
                    Object body = reqBytes.length == 0 ? null : JSON.readTree(reqBytes);

                    if ("POST".equals(method)
                            && "/v1/txn".equals(pathAndQuery)
                            && injected.compareAndSet(false, true)) {
                        realClient.request(
                                "POST",
                                "/v1/txn",
                                Map.of(
                                        "ops",
                                        List.of(Map.of(
                                                "op",
                                                "update",
                                                "path",
                                                "Customer/c1/Account/a1",
                                                "fields",
                                                Map.of("balance", "99.50")))));
                    }

                    int status;
                    byte[] respBytes;
                    try {
                        JsonNode ok = realClient.request(method, pathAndQuery, body);
                        status = 200;
                        respBytes = JSON.writeValueAsBytes(ok);
                    } catch (OliviaDbException err) {
                        status = err.status();
                        respBytes = JSON.writeValueAsBytes(err.problem());
                    }
                    ex.getResponseHeaders().set("content-type", "application/json");
                    ex.sendResponseHeaders(status, respBytes.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(respBytes);
                    }
                });
                proxy.start();
                try (OliviaDbClient proxied = OliviaDbClient.builder(URI.create(
                                "http://127.0.0.1:" + proxy.getAddress().getPort()))
                        .apiKey(container.key("migrator"))
                        .build()) {
                    BackfillRunner runner = new BackfillRunner(proxied);
                    BackfillRunner.Step step = BackfillRunner.Step.of(
                            "V003_contention", "Customer/Account", "balance", "balance_v2", true);
                    BackfillRunner.Report report = runner.run(step, BackfillRunner.Options.defaults());

                    assertTrue(injected.get());
                    assertEquals("applied", report.status());
                    assertEquals(1L, report.examined());
                    assertEquals(1L, report.copied());
                    assertEquals(1L, report.conflicts());

                    // The newer value (99.50) must be copied, never overwritten with stale 10.00.
                    JsonNode acct = getAccount(realClient, "c1", "a1");
                    assertEquals("99.50", acct.path("fields").path("balance").asText());
                    assertEquals(
                            "99.5000", acct.path("fields").path("balance_v2").asText());
                } finally {
                    proxy.stop(0);
                }
            }
        }
    }

    @Test
    void readmeYamlExampleRunsEndToEnd(@TempDir Path tempDir) throws Exception {
        try (OliviaDbContainer container = newBankContainer()) {
            container.start();
            try (OliviaDbClient client = container.http("migrator")) {
                seedAccounts(client);

                OliviaDbConnection conn = new OliviaDbConnection(
                        client, container.httpUri(), containerDeployer(container, tempDir, true, null));
                OliviaDbDatabase db = new OliviaDbDatabase(conn);

                try (Liquibase liquibase =
                        new Liquibase("changelogs/changelog-readme.yaml", new ClassLoaderResourceAccessor(), db)) {
                    liquibase.update();
                    assertEquals(2, db.getRanChangeSetList().size());
                }

                assertEquals(
                        "10.5000",
                        getAccount(client, "c1", "a1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
                assertEquals(
                        "42.1000",
                        getAccount(client, "c2", "b1")
                                .path("fields")
                                .path("balance_v2")
                                .asText());
            }
        }
    }
}
