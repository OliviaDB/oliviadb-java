// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import liquibase.Liquibase;
import liquibase.changelog.ChangeLogHistoryService;
import liquibase.changelog.ChangeLogHistoryServiceFactory;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.changelog.RanChangeSet;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.exception.LiquibaseException;
import liquibase.exception.LockException;
import liquibase.exception.ValidationFailedException;
import liquibase.lockservice.DatabaseChangeLogLock;
import liquibase.lockservice.LockService;
import liquibase.lockservice.LockServiceFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests against the live OliviaDB server started by {@code tools/test-server.sh}
 * ({@code OLIVIADB_SERVER_URL}, {@code OLIVIADB_API_KEY}).
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbServerIntegrationTest {
    private static OliviaDbClient newClient() {
        OliviaDbClient.Builder b = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"));
        String ca = System.getenv("OLIVIADB_CA_FILE");
        if (ca != null && !ca.isBlank()) {
            b.caFile(Path.of(ca));
        }
        return b.build();
    }

    private static List<String> uniqueNamespace() {
        return List.of("liquibase-it", UUID.randomUUID().toString());
    }

    @Test
    void databaseFactoryOpensViaUrlAndPersistsLockAndHistoryInOliviaDb(@TempDir Path tempDir) throws Exception {
        String ns = "liquibase-url/" + UUID.randomUUID();
        String url = OliviaDbDriver.URL_PREFIX + System.getenv("OLIVIADB_SERVER_URL") + "?namespace=" + ns;
        Properties props = new Properties();
        props.setProperty("password", System.getenv("OLIVIADB_API_KEY"));
        String ca = System.getenv("OLIVIADB_CA_FILE");
        if (ca != null && !ca.isBlank()) {
            props.setProperty("caFile", ca);
        }

        Database db = DatabaseFactory.getInstance()
                .openDatabase(url, null, null, null, props, new ClassLoaderResourceAccessor());
        assertInstanceOf(OliviaDbDatabase.class, db);
        OliviaDbDatabase oliviaDb = (OliviaDbDatabase) db;
        try {
            // Wire a schema deployer writing into tempDir (no local oliviadb binary needed for lock/history test).
            Path deployedFile = tempDir.resolve("schema.olv");
            oliviaDb.oliviaConnection().setSchemaDeployer((newSchema, previousSchema, allowBreaking, checkProfiles) -> {
                try {
                    Files.writeString(deployedFile, newSchema);
                } catch (Exception e) {
                    throw new SchemaDeployer.SchemaDeploymentException("write failed", e);
                }
                return new SchemaDeployer.SchemaPlanResult(false, List.of(), "ok");
            });

            try (Liquibase lb =
                    new Liquibase("changelogs/changelog-v1.xml", new ClassLoaderResourceAccessor(), oliviaDb)) {
                lb.update();
                // Second update is idempotent.
                lb.update();
                lb.tag("release-1");

                assertTrue(Files.exists(deployedFile));

                // Lock must be released after update.
                LockService lockService = LockServiceFactory.getInstance().getLockService(oliviaDb);
                assertEquals(0, lockService.listLocks().length);

                // History and tag persisted in OliviaDB agent state.
                ChangeLogHistoryService history =
                        ChangeLogHistoryServiceFactory.getInstance().getChangeLogService(oliviaDb);
                history.reset();
                List<RanChangeSet> ran = history.getRanChangeSets();
                assertEquals(1, ran.size());
                assertEquals("001-deploy-v1", ran.get(0).getId());
                assertEquals("oliviadb", ran.get(0).getAuthor());
                assertEquals(1, ran.get(0).getOrderExecuted());
                assertEquals("release-1", ran.get(0).getTag());
                assertTrue(history.tagExists("release-1"));
                assertFalse(history.tagExists("release-99"));

                // Schema baseline recorded in [<ns>, "schema"] key "current".
                JsonNode schemaDoc =
                        oliviaDb.client().stateGet(oliviaDb.namespace("schema"), OliviaDbExecutor.SCHEMA_KEY);
                assertNotNull(schemaDoc);
                assertEquals("bank", schemaDoc.path("value").path("name").asText());
                assertEquals(1L, schemaDoc.path("value").path("version").asLong());

                // Clear checksums and verify re-update succeeds by repopulating checksum.
                history.clearAllCheckSums();
                history.reset();
                assertNull(history.getRanChangeSets().get(0).getLastCheckSum());
                lb.update();
                history.reset();
                assertNotNull(history.getRanChangeSets().get(0).getLastCheckSum());

                // Clean up test namespace.
                history.destroy();
                lockService.destroy();
            }
        } finally {
            oliviaDb.close();
        }
    }

    @Test
    void lockServiceEnforcesAtomicExclusionAcrossConcurrentRunners() throws Exception {
        List<String> ns = uniqueNamespace();
        URI uri = URI.create(System.getenv("OLIVIADB_SERVER_URL"));
        try (OliviaDbClient c1 = newClient();
                OliviaDbClient c2 = newClient()) {
            OliviaDbDatabase db1 = new OliviaDbDatabase(new OliviaDbConnection(c1, uri, null, ns));
            OliviaDbDatabase db2 = new OliviaDbDatabase(new OliviaDbConnection(c2, uri, null, ns));

            OliviaDbLockService lock1 = new OliviaDbLockService();
            lock1.setDatabase(db1);
            OliviaDbLockService lock2 = new OliviaDbLockService();
            lock2.setDatabase(db2);
            lock2.setChangeLogLockWaitTime(100L);
            lock2.setChangeLogLockRecheckTime(25L);

            try {
                assertTrue(lock1.acquireLock());
                assertTrue(lock1.hasChangeLogLock());
                // Second runner cannot acquire while first holds the lock.
                assertFalse(lock2.acquireLock());
                assertFalse(lock2.hasChangeLogLock());

                DatabaseChangeLogLock[] locks = lock2.listLocks();
                assertEquals(1, locks.length);
                assertEquals(1, locks[0].getId());
                assertNotNull(locks[0].getLockedBy());

                LockException timeout = assertThrows(LockException.class, lock2::waitForLock);
                assertTrue(timeout.getMessage().contains("Currently locked by"));

                // Releasing lets the second runner acquire cleanly.
                lock1.releaseLock();
                assertEquals(0, lock2.listLocks().length);
                assertTrue(lock2.acquireLock());
                assertEquals(1, lock1.listLocks().length);

                // Force-release clears the lock from another instance.
                lock1.forceReleaseLock();
                assertEquals(0, lock1.listLocks().length);
            } finally {
                lock1.destroy();
            }
        }
    }

    @Test
    void checksumMismatchIsDetectedWhenChangeSetChangesAfterExecution() throws Exception {
        List<String> ns = uniqueNamespace();
        URI uri = URI.create(System.getenv("OLIVIADB_SERVER_URL"));
        try (OliviaDbClient client = newClient()) {
            SchemaDeployer noop = (n, p, b, cp) -> new SchemaDeployer.SchemaPlanResult(false, List.of(), "ok");
            OliviaDbDatabase db = new OliviaDbDatabase(new OliviaDbConnection(client, uri, noop, ns));

            DatabaseChangeLog cl1 = new DatabaseChangeLog("inline-checksum-test");
            ChangeSet cs1 = new ChangeSet("cs-1", "oliviadb", false, false, "inline-checksum-test", null, null, cl1);
            DeploySchemaChange c1 = new DeploySchemaChange();
            c1.setSchema("schema alpha version 1\naggregate A { key id: string(8)\n 1 x: int32 }");
            cs1.addChange(c1);
            cl1.addChangeSet(cs1);

            try {
                try (Liquibase lb = new Liquibase(
                        cl1,
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(client, uri, noop, ns)))) {
                    lb.update();
                }

                // Mutate the schema text of the already-ran changeset -> Liquibase must reject checksum mismatch.
                DatabaseChangeLog cl2 = new DatabaseChangeLog("inline-checksum-test");
                ChangeSet cs2 =
                        new ChangeSet("cs-1", "oliviadb", false, false, "inline-checksum-test", null, null, cl2);
                DeploySchemaChange c2 = new DeploySchemaChange();
                c2.setSchema("schema alpha version 1\naggregate A { key id: string(8)\n 1 x: int32\n 2 y: int32 }");
                cs2.addChange(c2);
                cl2.addChangeSet(cs2);

                try (Liquibase lb = new Liquibase(
                        cl2,
                        new ClassLoaderResourceAccessor(),
                        new OliviaDbDatabase(new OliviaDbConnection(client, uri, noop, ns)))) {
                    LiquibaseException ex = assertThrows(LiquibaseException.class, lb::update);
                    assertInstanceOf(ValidationFailedException.class, ex.getCause());
                    assertTrue(ex.getMessage().contains("check sum"), ex.getMessage());
                }
            } finally {
                ChangeLogHistoryServiceFactory.getInstance()
                        .getChangeLogService(db)
                        .destroy();
                LockServiceFactory.getInstance().getLockService(db).destroy();
            }
        }
    }
}
