// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Default {@link SchemaDeployer} that runs the {@code oliviadb} CLI to validate ({@code schema
 * check}), optionally check access profiles ({@code profile check}), plan ({@code schema plan
 * --json}), and deploy an {@code .olv} schema.
 *
 * <p>At least one deployment target must be configured: a local store directory ({@link
 * Builder#storeDir(Path)}, applied with {@code oliviadb schema apply --store}), a target schema
 * file ({@link Builder#schemaFile(Path)}, atomically replaced after planning), or a post-plan
 * deployment callback ({@link Builder#afterDeploy(Consumer)}, for example restarting an
 * {@code oliviadb-server} process or container with the new schema file).
 */
public final class CliSchemaDeployer implements SchemaDeployer {
    private static final System.Logger LOG = System.getLogger(CliSchemaDeployer.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Output of one {@code oliviadb} CLI invocation. */
    public record CliResult(int exitCode, String stdout, String stderr) {
        /** Normalizes {@code null} stdout and stderr streams to empty strings. */
        public CliResult {
            stdout = stdout == null ? "" : stdout;
            stderr = stderr == null ? "" : stderr;
        }

        String combinedOutput() {
            if (stderr.isBlank()) {
                return stdout.trim();
            }
            if (stdout.isBlank()) {
                return stderr.trim();
            }
            return stdout.trim() + "\n" + stderr.trim();
        }
    }

    /** Executes the {@code oliviadb} CLI with the given arguments (excluding the binary name). */
    @FunctionalInterface
    public interface CliRunner {
        /** Runs the CLI with {@code args} and returns its exit code and captured output. */
        CliResult run(List<String> args) throws IOException, InterruptedException;
    }

    private final CliRunner cliRunner;
    private final Path storeDir;
    private final Path schemaFile;
    private final Consumer<Path> afterDeploy;

    private CliSchemaDeployer(Builder builder) {
        this.cliRunner = builder.cliRunner != null ? builder.cliRunner : processRunner(builder.cliBinary);
        this.storeDir = builder.storeDir;
        this.schemaFile = builder.schemaFile;
        this.afterDeploy = builder.afterDeploy;
    }

    /** Creates a new builder for {@link CliSchemaDeployer}. */
    public static Builder builder() {
        return new Builder();
    }

    /** Builder configuring the CLI binary, runner, and deployment targets for {@link CliSchemaDeployer}. */
    public static final class Builder {
        private String cliBinary = "oliviadb";
        private CliRunner cliRunner;
        private Path storeDir;
        private Path schemaFile;
        private Consumer<Path> afterDeploy;

        private Builder() {}

        /** Path or executable name of the {@code oliviadb} CLI (default {@code "oliviadb"}). */
        public Builder cliBinary(String cliBinary) {
            this.cliBinary = Objects.requireNonNull(cliBinary, "cliBinary");
            return this;
        }

        /** Custom CLI runner (overrides {@link #cliBinary(String)}). */
        public Builder cliRunner(CliRunner cliRunner) {
            this.cliRunner = Objects.requireNonNull(cliRunner, "cliRunner");
            return this;
        }

        /** Local store directory passed to {@code oliviadb schema apply --store DIR}. */
        public Builder storeDir(Path storeDir) {
            this.storeDir = storeDir;
            return this;
        }

        /** Target {@code .olv} file atomically written after planning succeeds. */
        public Builder schemaFile(Path schemaFile) {
            this.schemaFile = schemaFile;
            return this;
        }

        /**
         * Callback invoked with the deployed {@code .olv} file path after planning succeeds and
         * any configured store/file update finishes (for example to restart the server).
         */
        public Builder afterDeploy(Consumer<Path> afterDeploy) {
            this.afterDeploy = afterDeploy;
            return this;
        }

        /** Builds an immutable {@link CliSchemaDeployer} instance. */
        public CliSchemaDeployer build() {
            return new CliSchemaDeployer(this);
        }
    }

    @Override
    public SchemaPlanResult deploy(
            String newSchema, String previousSchema, boolean allowBreaking, boolean checkProfiles)
            throws SchemaDeploymentException {
        Objects.requireNonNull(newSchema, "newSchema");
        if (storeDir == null && schemaFile == null && afterDeploy == null) {
            throw new SchemaDeploymentException(
                    "No schema deployment target configured on CliSchemaDeployer: configure storeDir,"
                            + " schemaFile, or afterDeploy (or supply a custom SchemaDeployer)");
        }

        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("oliviadb-liquibase-schema-");
            Path newFile = workDir.resolve("candidate.olv");
            Files.writeString(newFile, newSchema, StandardCharsets.UTF_8);

            // 1. Always check syntax and static validation first; invalid schemas are never deployable.
            CliResult check = invoke(List.of("schema", "check", newFile.toString()));
            if (check.exitCode() != 0) {
                throw new SchemaDeploymentException(
                        "oliviadb schema check failed (exit " + check.exitCode() + "): " + check.combinedOutput());
            }

            // 2. Optionally check profile access plans (refuses undeclared scans).
            if (checkProfiles) {
                CliResult profileCheck = invoke(List.of("profile", "check", newFile.toString()));
                if (profileCheck.exitCode() != 0) {
                    throw new SchemaDeploymentException("oliviadb profile check failed (exit "
                            + profileCheck.exitCode()
                            + "): "
                            + profileCheck.combinedOutput());
                }
            }

            // 3. Plan against the previous schema (or local store when no baseline is recorded yet).
            SchemaPlanResult planResult = planAgainstBaseline(workDir, newFile, previousSchema);
            enforcePlan(planResult, allowBreaking);

            // 4. Deploy to configured target(s).
            if (storeDir != null) {
                CliResult apply =
                        invoke(List.of("schema", "apply", newFile.toString(), "--store", storeDir.toString()));
                if (apply.exitCode() != 0) {
                    throw new SchemaDeploymentException(
                            "oliviadb schema apply failed (exit " + apply.exitCode() + "): " + apply.combinedOutput(),
                            planResult);
                }
            }

            Path deployedFile = newFile;
            if (schemaFile != null) {
                writeAtomically(schemaFile, newSchema);
                deployedFile = schemaFile;
            }
            if (afterDeploy != null) {
                try {
                    afterDeploy.accept(deployedFile);
                } catch (RuntimeException e) {
                    throw new SchemaDeploymentException("afterDeploy hook failed: " + e.getMessage(), planResult, e);
                }
            }
            return planResult;
        } catch (IOException e) {
            throw new SchemaDeploymentException("I/O error while deploying OliviaDB schema: " + e.getMessage(), e);
        } finally {
            deleteRecursively(workDir);
        }
    }

    private SchemaPlanResult planAgainstBaseline(Path workDir, Path newFile, String previousSchema)
            throws IOException, SchemaDeploymentException {
        if (previousSchema != null && !previousSchema.isBlank()) {
            Path oldFile = workDir.resolve("previous.olv");
            Files.writeString(oldFile, previousSchema, StandardCharsets.UTF_8);
            CliResult plan =
                    invoke(List.of("schema", "plan", newFile.toString(), "--against", oldFile.toString(), "--json"));
            return interpretPlanResult(plan);
        }
        if (storeDir != null && Files.isDirectory(storeDir)) {
            CliResult plan =
                    invoke(List.of("schema", "plan", newFile.toString(), "--against", storeDir.toString(), "--json"));
            if (plan.exitCode() == 3 && plan.combinedOutput().contains("no schema deployed")) {
                return new SchemaPlanResult(false, List.of(), plan.combinedOutput());
            }
            return interpretPlanResult(plan);
        }
        return new SchemaPlanResult(false, List.of(), "");
    }

    private static SchemaPlanResult interpretPlanResult(CliResult plan) throws SchemaDeploymentException {
        // A breaking plan exits 3 (2 up to OliviaDB 0.6); its JSON says what is breaking.
        boolean refused = plan.exitCode() == 2 || plan.exitCode() == 3;
        if (plan.exitCode() != 0 && !refused) {
            throw new SchemaDeploymentException(
                    "oliviadb schema plan failed (exit " + plan.exitCode() + "): " + plan.combinedOutput());
        }
        SchemaPlanResult parsed = parsePlanJson(plan.stdout(), plan.combinedOutput());
        if (refused && !parsed.breaking()) {
            // Refused for another reason than a breaking change (for example a bad baseline file).
            throw new SchemaDeploymentException(
                    "oliviadb schema plan refused the schema (exit " + plan.exitCode() + "): " + plan.combinedOutput());
        }
        return parsed;
    }

    /**
     * Parses the JSON output of {@code oliviadb schema plan NEW --against OLD --json}.
     *
     * <p>Exposed as a public helper so custom {@link SchemaDeployer} implementations (such as
     * container-based deployers) can share exact plan parsing with {@link CliSchemaDeployer}.
     */
    public static SchemaPlanResult parsePlanJson(String json, String rawOutput) throws SchemaDeploymentException {
        if (json == null || json.isBlank()) {
            // Fail closed: a plan we cannot read must not count as "not breaking".
            throw new SchemaDeploymentException("oliviadb schema plan --json printed no JSON: " + rawOutput);
        }
        try {
            JsonNode root = JSON.readTree(json);
            if (!root.isObject() || !root.has("breaking")) {
                throw new SchemaDeploymentException(
                        "oliviadb schema plan --json output has no \"breaking\" field: " + rawOutput);
            }
            boolean breaking = root.path("breaking").asBoolean(false);
            List<SchemaPlanChange> changes = new ArrayList<>();
            JsonNode arr = root.path("changes");
            if (arr.isArray()) {
                for (JsonNode c : arr) {
                    changes.add(new SchemaPlanChange(
                            c.path("what").asText(""),
                            c.path("change").asText(""),
                            c.path("breaking").asBoolean(false),
                            c.path("warning").asBoolean(false)));
                }
            }
            return new SchemaPlanResult(breaking, changes, rawOutput);
        } catch (IOException e) {
            throw new SchemaDeploymentException("Failed to parse oliviadb schema plan --json output: " + rawOutput, e);
        }
    }

    /**
     * Enforces the compatibility gate on a parsed plan: logs warnings, refuses breaking changes
     * unless {@code allowBreaking} is {@code true}, and logs a warning when breaking changes are
     * explicitly permitted.
     */
    public static void enforcePlan(SchemaPlanResult plan, boolean allowBreaking) throws SchemaDeploymentException {
        for (SchemaPlanChange w : plan.warnings()) {
            LOG.log(System.Logger.Level.WARNING, "OliviaDB schema plan warning: " + w.what() + ": " + w.change());
        }
        if (plan.breaking()) {
            StringBuilder details = new StringBuilder();
            for (SchemaPlanChange b : plan.breakingChanges()) {
                if (details.length() > 0) {
                    details.append("; ");
                }
                details.append(b.what()).append(": ").append(b.change());
            }
            String summary = details.length() > 0 ? details.toString() : plan.rawOutput();
            if (!allowBreaking) {
                throw new SchemaDeploymentException(
                        "Refusing incompatible OliviaDB schema change (set allowBreaking=true to override): " + summary,
                        plan);
            }
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Allowing breaking OliviaDB schema change because allowBreaking=true: " + summary);
        }
    }

    private CliResult invoke(List<String> args) throws SchemaDeploymentException {
        try {
            return cliRunner.run(args);
        } catch (IOException e) {
            throw new SchemaDeploymentException(
                    "Failed to execute oliviadb CLI (" + String.join(" ", args) + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SchemaDeploymentException("Interrupted while running oliviadb CLI", e);
        }
    }

    private static CliRunner processRunner(String cliBinary) {
        return args -> {
            List<String> cmd = new ArrayList<>(args.size() + 1);
            cmd.add(cliBinary);
            cmd.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            Process process = pb.start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = process.waitFor();
            return new CliResult(code, stdout, stderr);
        };
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, ".oliviadb-schema-", ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp directory.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup of temp directory.
        }
    }
}
