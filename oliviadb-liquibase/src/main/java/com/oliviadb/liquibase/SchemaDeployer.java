// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import java.util.List;
import java.util.Objects;

/**
 * Strategy for validating, planning, and deploying an OliviaDB {@code .olv} schema file.
 *
 * <p>OliviaDB does not expose a network endpoint to replace a server's schema: schema evolution is
 * checked with {@code oliviadb schema plan NEW --against OLD} and applied to a local store with
 * {@code oliviadb schema apply NEW --store DIR} or by updating the server's configured {@code .olv}
 * file and restarting the server ({@code docs/schema-language.md}, {@code docs/operations.md}).
 * {@link CliSchemaDeployer} implements this contract using the {@code oliviadb} CLI; callers with a
 * custom deployment mechanism (for example a container restart in tests) may supply their own
 * implementation or an {@code afterDeploy} hook on {@link CliSchemaDeployer}.
 */
public interface SchemaDeployer {
    /**
     * Validate, plan (against {@code previousSchema} when present), and deploy {@code newSchema}.
     *
     * <p>When planning detects breaking changes and {@code allowBreaking} is {@code false},
     * implementations must refuse the deployment and throw {@link SchemaDeploymentException}
     * naming every breaking change.
     *
     * @param newSchema the candidate {@code .olv} schema text
     * @param previousSchema the previously deployed {@code .olv} schema text, or {@code null} on
     *     initial deployment
     * @param allowBreaking whether to allow changes that {@code oliviadb schema plan} reports as
     *     breaking
     * @param checkProfiles whether to also run {@code oliviadb profile check} on {@code newSchema}
     * @return the plan result (changes, warnings, and whether breaking changes were present)
     * @throws SchemaDeploymentException if validation, planning, or deployment fails
     */
    SchemaPlanResult deploy(String newSchema, String previousSchema, boolean allowBreaking, boolean checkProfiles)
            throws SchemaDeploymentException;

    /** One entry from {@code oliviadb schema plan --json}. */
    record SchemaPlanChange(String what, String change, boolean breaking, boolean warning) {
        /** Validates that {@code what} and {@code change} are non-null. */
        public SchemaPlanChange {
            Objects.requireNonNull(what, "what");
            Objects.requireNonNull(change, "change");
        }
    }

    /** Result of planning a candidate {@code .olv} schema against the deployed schema. */
    record SchemaPlanResult(boolean breaking, List<SchemaPlanChange> changes, String rawOutput) {
        /** Copies {@code changes} defensively and normalizes {@code null} {@code rawOutput} to {@code ""}. */
        public SchemaPlanResult {
            changes = List.copyOf(Objects.requireNonNull(changes, "changes"));
            rawOutput = rawOutput == null ? "" : rawOutput;
        }

        /** All changes flagged as {@code breaking: true}. */
        public List<SchemaPlanChange> breakingChanges() {
            return changes.stream().filter(SchemaPlanChange::breaking).toList();
        }

        /** All changes flagged as {@code warning: true}. */
        public List<SchemaPlanChange> warnings() {
            return changes.stream().filter(SchemaPlanChange::warning).toList();
        }
    }

    /** Raised when schema validation, planning, or deployment fails or is refused. */
    final class SchemaDeploymentException extends Exception {
        private static final long serialVersionUID = 1L;
        private final SchemaPlanResult planResult;

        /** Creates a deployment exception with the given detail message. */
        public SchemaDeploymentException(String message) {
            this(message, null, null);
        }

        /** Creates a deployment exception with the given detail message and cause. */
        public SchemaDeploymentException(String message, Throwable cause) {
            this(message, null, cause);
        }

        /** Creates a deployment exception carrying the refused {@code planResult}. */
        public SchemaDeploymentException(String message, SchemaPlanResult planResult) {
            this(message, planResult, null);
        }

        /** Creates a deployment exception carrying the refused {@code planResult} and underlying cause. */
        public SchemaDeploymentException(String message, SchemaPlanResult planResult, Throwable cause) {
            super(message, cause);
            this.planResult = planResult;
        }

        /** The parsed plan result when the failure came from a refused plan, or {@code null}. */
        public SchemaPlanResult planResult() {
            return planResult;
        }
    }
}
