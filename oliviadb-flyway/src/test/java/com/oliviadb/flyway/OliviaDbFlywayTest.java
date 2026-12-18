// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.flyway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.liquibase.SchemaDeployer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.Test;

/**
 * Flyway runs the migrations against an in-memory H2 history. The deployer is a fake that follows
 * the contract of {@link SchemaDeployer}: breaking changes are refused unless allowed. The expected
 * behaviour is Flyway's ({@code migrate} runs pending migrations once, in version order; {@code
 * validate} fails a migration whose checksum changed) and the one this module documents.
 */
class OliviaDbFlywayTest {
    private static final String V1 =
            "schema bank version 1\naggregate A {\n  key id: string(4)\n  1 name: string(10)\n}\n";
    private static final String V2 = "schema bank version 2\naggregate A {\n  key id: string(4)\n  1 name: string(10)\n"
            + "  2 phone: string(20) optional\n}\n";
    private static final String BREAKING = "schema bank version 3\naggregate A {\n  key id: string(4)\n}\n";

    private static final class Memory implements OliviaDbMigrations.BaselineStore {
        String source;
        int writes;

        @Override
        public String read() {
            return source;
        }

        @Override
        public void write(Map<String, Object> record) {
            source = (String) record.get("source");
            writes++;
        }
    }

    private static final class FakeDeployer implements SchemaDeployer {
        final List<String> previous = new ArrayList<>();

        @Override
        public SchemaPlanResult deploy(String n, String p, boolean allowBreaking, boolean checkProfiles)
                throws SchemaDeploymentException {
            previous.add(p);
            boolean breaking = n.contains("version 3");
            if (breaking && !allowBreaking) {
                throw new SchemaDeploymentException("breaking change: field name removed");
            }
            return new SchemaPlanResult(breaking, List.of(), "");
        }
    }

    /** Flyway wraps what a migration throws: its message and the causes' together. */
    private static String all(Throwable t) {
        StringBuilder b = new StringBuilder();
        for (; t != null; t = t.getCause()) {
            b.append(t.getMessage()).append(" | ");
        }
        return b.toString();
    }

    private static Flyway flyway(String db, JavaMigration... migrations) {
        return Flyway.configure()
                .dataSource("jdbc:h2:mem:" + db + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "")
                .javaMigrations(migrations)
                .locations("classpath:no-such-location")
                .load();
    }

    @Test
    void migrationsDeployInVersionOrderAndEachRunsOnce() {
        Memory mem = new Memory();
        FakeDeployer dep = new FakeDeployer();
        OliviaDbMigrations m = new OliviaDbMigrations(null, dep, mem);
        Flyway f = flyway(
                "order",
                new DeploySchemaMigration("2", "add phone", m, V2, "v2.olv", false, false),
                new DeploySchemaMigration("1", "bank", m, V1, "v1.olv", false, false));
        assertEquals(2, f.migrate().migrationsExecuted);
        // The second deploy was planned against the first: the baseline is what the first recorded.
        assertNull(dep.previous.get(0));
        assertEquals(V1, dep.previous.get(1));
        assertEquals(V2, mem.source);
        // Nothing pending: no second deploy.
        assertEquals(0, f.migrate().migrationsExecuted);
        assertEquals(2, mem.writes);
    }

    @Test
    void aBreakingChangeFailsTheMigrationAndLeavesTheBaseline() {
        Memory mem = new Memory();
        OliviaDbMigrations m = new OliviaDbMigrations(null, new FakeDeployer(), mem);
        Flyway f = flyway(
                "breaking",
                new DeploySchemaMigration("1", "bank", m, V1, "v1.olv", false, false),
                new DeploySchemaMigration("2", "drop name", m, BREAKING, "v3.olv", false, false));
        FlywayException e = assertThrows(FlywayException.class, f::migrate);
        assertTrue(all(e).contains("breaking change"), all(e));
        assertEquals(V1, mem.source, "the refused schema is not recorded");
        // Allowing it is a different migration (a different checksum): a reviewed decision.
        Memory mem2 = new Memory();
        OliviaDbMigrations m2 = new OliviaDbMigrations(null, new FakeDeployer(), mem2);
        Flyway g = flyway(
                "allowed",
                new DeploySchemaMigration("1", "bank", m2, V1, "v1.olv", false, false),
                new DeploySchemaMigration("2", "drop name", m2, BREAKING, "v3.olv", true, false));
        assertEquals(2, g.migrate().migrationsExecuted);
        assertEquals(BREAKING, mem2.source);
    }

    @Test
    void aSchemaEditedAfterItRanFailsValidate() {
        String url = "jdbc:h2:mem:edit" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        OliviaDbMigrations m = new OliviaDbMigrations(null, new FakeDeployer(), new Memory());
        Flyway.configure()
                .dataSource(url, "sa", "")
                .javaMigrations(new DeploySchemaMigration("1", "bank", m, V1, "v1.olv", false, false))
                .locations("classpath:no-such-location")
                .load()
                .migrate();
        Flyway edited = Flyway.configure()
                .dataSource(url, "sa", "")
                .javaMigrations(new DeploySchemaMigration("1", "bank", m, V2, "v1.olv", false, false))
                .locations("classpath:no-such-location")
                .load();
        FlywayException e = assertThrows(FlywayException.class, edited::validate);
        assertTrue(e.getMessage().toLowerCase().contains("checksum"), e.getMessage());
    }

    @Test
    void aBackfillMigrationNeedsAClientAndHasTheStepsChecksum() {
        OliviaDbMigrations m = new OliviaDbMigrations(null, new FakeDeployer(), new Memory());
        BackfillMigration a = new BackfillMigration("3", "copy", m, "copy-name", "A", "name", "full_name", false);
        BackfillMigration b = new BackfillMigration("3", "copy", m, "copy-name", "A", "name", "other", false);
        assertTrue(!a.getChecksum().equals(b.getChecksum()), "a changed step has another checksum");
        Flyway f = flyway("backfill", a);
        FlywayException e = assertThrows(FlywayException.class, f::migrate);
        assertTrue(all(e).contains("needs an OliviaDbClient"), all(e));
    }
}
