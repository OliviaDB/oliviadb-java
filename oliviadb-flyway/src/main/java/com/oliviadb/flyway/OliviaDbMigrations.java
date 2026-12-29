// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.flyway;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.liquibase.BackfillRunner;
import com.oliviadb.liquibase.SchemaDeployer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a Flyway migration does to OliviaDB: deploy a schema (planned against the baseline the
 * previous deploy recorded; a breaking change refused unless allowed) and run a guarded,
 * resumable backfill.
 *
 * <p>Flyway keeps its own history (which migrations ran, their checksums) in the JDBC database it
 * is configured with: OliviaDB has no JDBC driver, so that database is the application's
 * relational one or a small one kept for the purpose. The schema baseline and the backfill
 * checkpoints are kept in OliviaDB agent state, as the Liquibase extension and {@code oliviadb
 * migrate} do ({@code ["flyway","schema"]} key {@code "current"}; {@code ["migrations"]}).
 */
public final class OliviaDbMigrations {
    /** Where the deployed schema is recorded. */
    public static final List<String> SCHEMA_NAMESPACE = List.of("flyway", "schema");

    /** Key name storing the current deployed schema baseline record under {@link #SCHEMA_NAMESPACE}. */
    public static final String SCHEMA_KEY = "current";

    private static final Pattern SCHEMA_HEADER =
            Pattern.compile("^\\s*schema\\s+(\\S+)\\s+version\\s+(\\d+)", Pattern.MULTILINE);

    /** The place the deployed schema's source is kept: agent state, or memory in tests. */
    public interface BaselineStore {
        /** The source of the schema deployed last, or {@code null} when none was. */
        String read();

        /** Persists the deployed schema baseline record. */
        void write(Map<String, Object> record);
    }

    private final OliviaDbClient client;
    private final SchemaDeployer deployer;
    private final BaselineStore baseline;

    /**
     * Creates a migration helper backed by OliviaDB agent state for schema baselines and checkpoints.
     *
     * @param client the OliviaDB client (key with the {@code memory} profile plus the grants the
     *     backfills need)
     * @param deployer how a planned schema is deployed, such as a {@code CliSchemaDeployer}
     */
    public OliviaDbMigrations(OliviaDbClient client, SchemaDeployer deployer) {
        this(client, deployer, new StateBaseline(client));
    }

    /** With a baseline kept elsewhere; {@code client} may be {@code null} when only schemas are deployed. */
    public OliviaDbMigrations(OliviaDbClient client, SchemaDeployer deployer, BaselineStore baseline) {
        this.client = client;
        this.deployer = Objects.requireNonNull(deployer, "deployer");
        this.baseline = Objects.requireNonNull(baseline, "baseline");
    }

    /**
     * Plan {@code schemaText} against the recorded baseline, refuse breaking changes unless
     * {@code allowBreaking}, deploy it and record it as the new baseline.
     */
    public SchemaDeployer.SchemaPlanResult deploySchema(
            String schemaText, String source, String migration, boolean allowBreaking, boolean checkProfiles)
            throws SchemaDeployer.SchemaDeploymentException {
        String previous;
        try {
            previous = baseline.read();
        } catch (RuntimeException e) {
            throw new SchemaDeployer.SchemaDeploymentException(
                    "Failed to read the deployed schema baseline from OliviaDB: " + e.getMessage(), e);
        }
        SchemaDeployer.SchemaPlanResult result = deployer.deploy(schemaText, previous, allowBreaking, checkProfiles);
        Map<String, Object> record = new LinkedHashMap<>();
        Matcher m = SCHEMA_HEADER.matcher(schemaText);
        if (m.find()) {
            record.put("name", m.group(1));
            record.put("version", Long.parseLong(m.group(2)));
        }
        record.put("sha256", sha256Hex(schemaText));
        record.put("source", schemaText);
        record.put("sourceDescription", source);
        record.put("deployedAt", System.currentTimeMillis());
        record.put("migration", migration);
        record.put("allowBreaking", allowBreaking);
        record.put("breaking", result.breaking());
        try {
            baseline.write(record);
        } catch (RuntimeException e) {
            throw new SchemaDeployer.SchemaDeploymentException(
                    "The schema was deployed, but recording its baseline in OliviaDB failed: " + e.getMessage(), e);
        }
        return result;
    }

    /** Run (or resume) a guarded backfill; a dry run changes nothing. */
    public BackfillRunner.Report backfill(BackfillRunner.Step step, BackfillRunner.Options options)
            throws BackfillRunner.BackfillException {
        if (client == null) {
            throw new BackfillRunner.BackfillException("backfill needs an OliviaDbClient");
        }
        return new BackfillRunner(client).run(step, options);
    }

    static String sha256Hex(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record StateBaseline(OliviaDbClient client) implements BaselineStore {
        @Override
        public String read() {
            JsonNode current = client.stateGet(SCHEMA_NAMESPACE, SCHEMA_KEY);
            if (current == null) {
                return null;
            }
            JsonNode src = current.path("value").get("source");
            return src != null && src.isTextual() ? src.asText() : null;
        }

        @Override
        public void write(Map<String, Object> record) {
            client.statePut(SCHEMA_NAMESPACE, SCHEMA_KEY, record, null, null);
        }
    }
}
