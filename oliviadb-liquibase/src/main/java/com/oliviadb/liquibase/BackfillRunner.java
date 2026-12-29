// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Guarded, resumable field backfill over OliviaDB's HTTP API, equivalent to {@code oliviadb
 * migrate} ({@code docs/migrations.md}).
 *
 * <p>For each node of the target type path (walking aggregates and child types page by page), the
 * runner executes one guarded transaction ({@code POST /v1/txn}): {@code check} that the source
 * field still holds the value read, then {@code update} the destination field to that value. If a
 * concurrent writer updates the source field in between, the server refuses with HTTP 412 naming
 * the source field, and the runner re-reads the node and retries with the new value so concurrent
 * writers are never overwritten.
 *
 * <p>Progress and completion are recorded in OliviaDB agent state under namespace {@code
 * ["migrations"]} (key {@code step.name()}), matching {@code oliviadb migrate}'s record layout so
 * interrupted runs resume after the last completed page and completed steps are not re-executed.
 */
public final class BackfillRunner {
    /** Agent-state namespace shared with {@code oliviadb migrate} ({@code docs/migrations.md}). */
    public static final List<String> MIGRATIONS_NAMESPACE = List.of("migrations");

    private final OliviaDbClient client;
    private final AfterCheckpoint afterCheckpoint;
    private long checkpoints;

    /** Callback invoked after each page checkpoint (receives 1-based checkpoint count). */
    @FunctionalInterface
    public interface AfterCheckpoint {
        /** Called after checkpoint {@code checkpointNumber} has been persisted. */
        void onCheckpoint(long checkpointNumber) throws BackfillException;
    }

    /** Validated backfill step specification. */
    public record Step(String name, List<String> types, String from, String to, boolean onlyDefault, String hash) {
        /** Creates and validates a backfill step specification and computes its canonical SHA-256 hash. */
        public static Step of(String name, String typePath, String from, String to, boolean onlyDefault) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("step name must not be blank");
            }
            List<String> types = parseTypePath(typePath);
            if (from == null || from.isBlank()) {
                throw new IllegalArgumentException("source field 'from' must not be blank");
            }
            if (to == null || to.isBlank()) {
                throw new IllegalArgumentException("destination field 'to' must not be blank");
            }
            if (from.equals(to)) {
                throw new IllegalArgumentException("source field 'from' and destination field 'to' must differ");
            }
            String canonical = canonicalStatement(types, from, to, onlyDefault);
            return new Step(name.trim(), types, from.trim(), to.trim(), onlyDefault, sha256Hex(canonical));
        }

        /** Parses a slash-separated aggregate/child type path (rejecting blank segments, wildcards, and placeholders). */
        public static List<String> parseTypePath(String typePath) {
            if (typePath == null || typePath.isBlank()) {
                throw new IllegalArgumentException("type path must not be blank (e.g. Customer/Account)");
            }
            String[] raw = typePath.trim().split("/", -1);
            List<String> out = new ArrayList<>(raw.length);
            for (String seg : raw) {
                if (seg.isEmpty() || "*".equals(seg) || seg.contains("{") || seg.contains("}")) {
                    throw new IllegalArgumentException(
                            "type path must be Aggregate[/Child...] without wildcards or placeholders, got: "
                                    + typePath);
                }
                out.add(seg);
            }
            return List.copyOf(out);
        }

        /** Formats the canonical migration statement hashed to detect step changes across restarts. */
        public static String canonicalStatement(List<String> types, String from, String to, boolean onlyDefault) {
            String base = "for " + String.join("/", types) + " set " + to + " = " + from;
            return onlyDefault ? base + " where " + to + " = default" : base;
        }
    }

    /** Execution options for {@link BackfillRunner#run(Step, Options)}. */
    public record Options(int pageSize, int concurrency, int maxContentionRetries, boolean dryRun) {
        /** Default listing page size (100 nodes). */
        public static final int DEFAULT_PAGE_SIZE = 100;
        /** Default per-page worker concurrency (1). */
        public static final int DEFAULT_CONCURRENCY = 1;
        /** Default retry budget per node on 412 contention (8). */
        public static final int DEFAULT_CONTENTION_RETRIES = 8;

        /** Validates option bounds ({@code pageSize} 1..1000, {@code concurrency} 1..64, {@code maxContentionRetries >= 0}). */
        public Options {
            if (pageSize < 1 || pageSize > 1000) {
                throw new IllegalArgumentException("pageSize must be between 1 and 1000, got " + pageSize);
            }
            if (concurrency < 1 || concurrency > 64) {
                throw new IllegalArgumentException("concurrency must be between 1 and 64, got " + concurrency);
            }
            if (maxContentionRetries < 0) {
                throw new IllegalArgumentException("maxContentionRetries must be >= 0, got " + maxContentionRetries);
            }
        }

        /** Returns default backfill execution options (pageSize=100, concurrency=1, maxContentionRetries=8, dryRun=false). */
        public static Options defaults() {
            return new Options(DEFAULT_PAGE_SIZE, DEFAULT_CONCURRENCY, DEFAULT_CONTENTION_RETRIES, false);
        }
    }

    /** Summary of one backfill execution. */
    public record Report(
            String step, String status, long examined, long copied, long skipped, long conflicts, String resumedFrom) {}

    /** Raised when a backfill step fails or is refused. */
    public static final class BackfillException extends Exception {
        private static final long serialVersionUID = 1L;

        /** Creates a backfill exception with the given detail message. */
        public BackfillException(String message) {
            super(message);
        }

        /** Creates a backfill exception with the given detail message and underlying cause. */
        public BackfillException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Creates a backfill runner using {@code client} with no checkpoint callback. */
    public BackfillRunner(OliviaDbClient client) {
        this(client, null);
    }

    /** Creates a backfill runner using {@code client} and optional {@code afterCheckpoint} hook. */
    public BackfillRunner(OliviaDbClient client, AfterCheckpoint afterCheckpoint) {
        this.client = Objects.requireNonNull(client, "client");
        this.afterCheckpoint = afterCheckpoint;
    }

    /** Runs a single backfill step, resuming if a running checkpoint exists in {@code ["migrations"]}. */
    public Report run(Step step, Options options) throws BackfillException {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(options, "options");

        JsonNode existing;
        try {
            existing = client.stateGet(MIGRATIONS_NAMESPACE, step.name());
        } catch (RuntimeException e) {
            throw new BackfillException("Reading migration state for " + step.name() + ": " + e.getMessage(), e);
        }

        String cursor = null;
        long baseExamined = 0L;
        long baseCopied = 0L;
        long baseSkipped = 0L;

        if (existing != null) {
            JsonNode val = existing.path("value");
            String recordedHash = val.path("hash").asText(null);
            if (!step.hash().equals(recordedHash)) {
                throw new BackfillException(step.name()
                        + ": the backfill step was changed after it was recorded (recorded hash "
                        + recordedHash
                        + "); define a new step name for a different backfill");
            }
            if ("done".equals(val.path("status").asText())) {
                return new Report(step.name(), "already applied", 0L, 0L, 0L, 0L, null);
            }
            JsonNode curNode = val.get("cursor");
            if (curNode != null && curNode.isTextual()) {
                cursor = curNode.asText();
            }
            baseExamined = val.path("examined").asLong(0L);
            baseCopied = val.path("copied").asLong(0L);
            baseSkipped = val.path("skipped").asLong(0L);
        }

        List<String> resumeKeys = null;
        if (cursor != null) {
            String[] segs = cursor.split("/", -1);
            if (segs.length != 2 * step.types().size()) {
                throw new BackfillException(
                        step.name() + ": recorded cursor '" + cursor + "' does not match type path " + step.types());
            }
            resumeKeys = new ArrayList<>(step.types().size());
            for (int i = 1; i < segs.length; i += 2) {
                resumeKeys.add(segs[i]);
            }
        }

        WalkState walk = new WalkState(step, options, cursor, baseExamined, baseCopied, baseSkipped);
        walk(walk, 0, "", resumeKeys);

        if (options.dryRun()) {
            return new Report(step.name(), "dry run", walk.examined, walk.copied, walk.skipped, walk.conflicts, cursor);
        }

        Map<String, Object> doneRecord = new LinkedHashMap<>();
        doneRecord.put("status", "done");
        doneRecord.put("hash", step.hash());
        doneRecord.put("cursor", walk.lastPath);
        doneRecord.put("examined", walk.baseExamined + walk.examined);
        doneRecord.put("copied", walk.baseCopied + walk.copied);
        doneRecord.put("skipped", walk.baseSkipped + walk.skipped);
        doneRecord.put("database_version", walk.databaseVersion);
        putState(step.name(), doneRecord);

        return new Report(step.name(), "applied", walk.examined, walk.copied, walk.skipped, walk.conflicts, cursor);
    }

    private void walk(WalkState walk, int level, String parent, List<String> resume) throws BackfillException {
        boolean leaf = level + 1 == walk.step.types().size();
        String listPath = level == 0
                ? walk.step.types().get(0)
                : parent + "/" + walk.step.types().get(level);
        String after = null;

        if (resume != null) {
            String resumeKey = resume.get(level);
            if (!leaf) {
                walk(walk, level + 1, listPath + "/" + resumeKey, resume);
            }
            after = resumeKey;
        }

        while (true) {
            StringBuilder query = new StringBuilder("/v1/aggregates/")
                    .append(listPath)
                    .append("?limit=")
                    .append(walk.options.pageSize());
            if (after != null) {
                query.append("&after=").append(urlEncode(after));
            }
            JsonNode page;
            try {
                page = client.request("GET", query.toString(), null);
            } catch (OliviaDbException.NotFoundException e) {
                if (resume != null && after != null && level > 0) {
                    // Resumed parent was deleted after the checkpoint: nothing left under it.
                    return;
                }
                throw new BackfillException(walk.step.name() + ": listing " + listPath + ": " + e.getMessage(), e);
            } catch (RuntimeException e) {
                throw new BackfillException(walk.step.name() + ": listing " + listPath + ": " + e.getMessage(), e);
            }

            JsonNode nodesArray = page.path("nodes");
            List<JsonNode> nodes = new ArrayList<>();
            if (nodesArray.isArray()) {
                for (JsonNode n : nodesArray) {
                    nodes.add(n);
                }
            }

            if (leaf && walk.options.concurrency() > 1 && !walk.options.dryRun() && nodes.size() > 1) {
                copyPageConcurrently(walk, nodes);
            } else {
                for (JsonNode node : nodes) {
                    String path = node.path("path").asText(null);
                    if (path == null) {
                        throw new BackfillException(walk.step.name() + ": server returned a node without a path");
                    }
                    if (leaf) {
                        CopyOutcome outcome = copyNode(walk.step, walk.options, node, path);
                        walk.addOutcome(outcome);
                        walk.lastPath = path;
                    } else {
                        walk(walk, level + 1, path, null);
                    }
                }
            }

            if (leaf) {
                checkpoint(walk);
            }

            JsonNode next = page.get("next");
            if (next != null && next.isTextual()) {
                after = next.asText();
            } else {
                return;
            }
        }
    }

    private void copyPageConcurrently(WalkState walk, List<JsonNode> nodes) throws BackfillException {
        int threads = Math.min(walk.options.concurrency(), nodes.size());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<CopyOutcome>> futures = new ArrayList<>(nodes.size());
        try {
            for (JsonNode node : nodes) {
                String path = node.path("path").asText(null);
                if (path == null) {
                    throw new BackfillException(walk.step.name() + ": server returned a node without a path");
                }
                futures.add(pool.submit(() -> copyNode(walk.step, walk.options, node, path)));
            }
            BackfillException firstError = null;
            for (Future<CopyOutcome> f : futures) {
                try {
                    walk.addOutcome(f.get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (firstError == null) {
                        firstError = new BackfillException("Backfill interrupted while copying page", e);
                    }
                } catch (ExecutionException e) {
                    if (firstError == null) {
                        Throwable cause = e.getCause();
                        firstError = cause instanceof BackfillException be
                                ? be
                                : new BackfillException(
                                        walk.step.name() + ": " + (cause == null ? e.getMessage() : cause.getMessage()),
                                        cause);
                    }
                }
            }
            if (firstError != null) {
                throw firstError;
            }
            JsonNode last = nodes.get(nodes.size() - 1);
            walk.lastPath = last.path("path").asText(null);
        } finally {
            pool.shutdownNow();
        }
    }

    private CopyOutcome copyNode(Step step, Options options, JsonNode initialNode, String path)
            throws BackfillException {
        JsonNode current = initialNode;
        long examined = 0L;
        long copied = 0L;
        long skipped = 0L;
        long conflicts = 0L;
        String version = null;

        for (int attempt = 0; attempt <= options.maxContentionRetries(); attempt++) {
            JsonNode fields = current.path("fields");
            JsonNode oldVal = fields.get(step.from());
            if (oldVal == null) {
                throw new BackfillException(path
                        + ": the profile shows no field '"
                        + step.from()
                        + "' (is the field name right and granted by the profile?)");
            }
            JsonNode newVal = fields.get(step.to());
            if (newVal == null) {
                throw new BackfillException(path
                        + ": no field '"
                        + step.to()
                        + "' (deploy the schema that adds it first and grant update ... fields("
                        + step.to()
                        + "))");
            }
            if (attempt == 0) {
                examined = 1L;
            }
            if (equalValues(oldVal, newVal) || (step.onlyDefault() && !isDefault(newVal))) {
                skipped = 1L;
                return new CopyOutcome(examined, copied, skipped, conflicts, version);
            }
            if (options.dryRun()) {
                copied = 1L;
                return new CopyOutcome(examined, copied, skipped, conflicts, version);
            }

            Map<String, Object> checkOp = new LinkedHashMap<>();
            checkOp.put("op", "check");
            checkOp.put("path", path);
            checkOp.put("where", Map.of(step.from(), oldVal));

            Map<String, Object> updateOp = new LinkedHashMap<>();
            updateOp.put("op", "update");
            updateOp.put("path", path);
            updateOp.put("fields", Map.of(step.to(), oldVal));

            Map<String, Object> txnBody = Map.of("ops", List.of(checkOp, updateOp));
            try {
                JsonNode resp = client.request("POST", "/v1/txn", txnBody);
                JsonNode v = resp.get("version");
                if (v != null && !v.isNull()) {
                    version = v.isTextual() ? v.asText() : Long.toString(v.asLong());
                }
                copied = 1L;
                return new CopyOutcome(examined, copied, skipped, conflicts, version);
            } catch (OliviaDbException.PreconditionFailedException e) {
                if (e.field().filter(step.from()::equals).isPresent()) {
                    conflicts += 1L;
                    try {
                        current = client.request("GET", "/v1/aggregates/" + path, null);
                    } catch (OliviaDbException.NotFoundException deleted) {
                        return new CopyOutcome(examined, copied, skipped, conflicts, version);
                    } catch (RuntimeException rereadErr) {
                        throw new BackfillException(path + ": " + rereadErr.getMessage(), rereadErr);
                    }
                } else {
                    throw new BackfillException(path + ": " + e.getMessage(), e);
                }
            } catch (OliviaDbException.NotFoundException deleted) {
                return new CopyOutcome(examined, copied, skipped, conflicts, version);
            } catch (RuntimeException e) {
                throw new BackfillException(path + ": " + e.getMessage(), e);
            }
        }
        throw new BackfillException(path
                + ": field '"
                + step.from()
                + "' changed "
                + (options.maxContentionRetries() + 1)
                + " times while being copied; stop concurrent writers or retry later");
    }

    private void checkpoint(WalkState walk) throws BackfillException {
        if (walk.options.dryRun() || walk.lastPath == null) {
            return;
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("status", "running");
        rec.put("hash", walk.step.hash());
        rec.put("cursor", walk.lastPath);
        rec.put("examined", walk.baseExamined + walk.examined);
        rec.put("copied", walk.baseCopied + walk.copied);
        rec.put("skipped", walk.baseSkipped + walk.skipped);
        putState(walk.step.name(), rec);
        checkpoints += 1L;
        if (afterCheckpoint != null) {
            afterCheckpoint.onCheckpoint(checkpoints);
        }
    }

    private void putState(String stepName, Map<String, Object> record) throws BackfillException {
        try {
            client.statePut(MIGRATIONS_NAMESPACE, stepName, record, null, null);
        } catch (RuntimeException e) {
            throw new BackfillException("Recording migration progress for " + stepName + ": " + e.getMessage(), e);
        }
    }

    /**
     * Returns whether {@code v} holds an OliviaDB type default (null, {@code false}, numeric zero,
     * empty string, or zero-valued decimal string such as {@code "0.00"}).
     */
    static boolean isDefault(JsonNode v) {
        if (v == null || v.isNull()) {
            return true;
        }
        if (v.isBoolean()) {
            return !v.asBoolean();
        }
        if (v.isNumber()) {
            return v.asDouble() == 0.0;
        }
        if (v.isTextual()) {
            String s = v.asText();
            if (s.isEmpty()) {
                return true;
            }
            DecimalParts d = parseDecimal(s);
            return d != null && d.intDigits().isEmpty() && d.fracDigits().isEmpty();
        }
        return false;
    }

    /**
     * Returns whether two JSON field values are equal, treating decimal strings with different
     * scales (e.g. {@code "12.50"} and {@code "12.5000"}, or {@code "-0.00"} and {@code "0"}) as
     * equal, matching {@code oliviadb migrate}.
     */
    static boolean equalValues(JsonNode a, JsonNode b) {
        if (Objects.equals(a, b)) {
            return true;
        }
        if (a != null && b != null && a.isTextual() && b.isTextual()) {
            DecimalParts da = parseDecimal(a.asText());
            DecimalParts db = parseDecimal(b.asText());
            return da != null && da.equals(db);
        }
        return false;
    }

    private record DecimalParts(boolean negative, String intDigits, String fracDigits) {}

    private static DecimalParts parseDecimal(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        boolean neg = false;
        String rest = s;
        if (rest.startsWith("-")) {
            neg = true;
            rest = rest.substring(1);
        } else if (rest.startsWith("+")) {
            rest = rest.substring(1);
        }
        int dot = rest.indexOf('.');
        String intPart = dot >= 0 ? rest.substring(0, dot) : rest;
        String fracPart = dot >= 0 ? rest.substring(dot + 1) : "";
        if ((intPart.isEmpty() && fracPart.isEmpty()) || !allAsciiDigits(intPart) || !allAsciiDigits(fracPart)) {
            return null;
        }
        String trimmedInt = stripLeadingZeros(intPart);
        String trimmedFrac = stripTrailingZeros(fracPart);
        boolean effectiveNeg = neg && !(trimmedInt.isEmpty() && trimmedFrac.isEmpty());
        return new DecimalParts(effectiveNeg, trimmedInt, trimmedFrac);
    }

    private static boolean allAsciiDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static String stripLeadingZeros(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == '0') {
            i++;
        }
        return s.substring(i);
    }

    private static String stripTrailingZeros(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') {
            end--;
        }
        return s.substring(0, end);
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String sha256Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record CopyOutcome(long examined, long copied, long skipped, long conflicts, String version) {}

    private static final class WalkState {
        final Step step;
        final Options options;
        final long baseExamined;
        final long baseCopied;
        final long baseSkipped;
        String lastPath;
        long examined;
        long copied;
        long skipped;
        long conflicts;
        String databaseVersion;

        WalkState(Step step, Options options, String lastPath, long baseExamined, long baseCopied, long baseSkipped) {
            this.step = step;
            this.options = options;
            this.lastPath = lastPath;
            this.baseExamined = baseExamined;
            this.baseCopied = baseCopied;
            this.baseSkipped = baseSkipped;
        }

        void addOutcome(CopyOutcome o) {
            this.examined += o.examined();
            this.copied += o.copied();
            this.skipped += o.skipped();
            this.conflicts += o.conflicts();
            if (o.version() != null) {
                if (this.databaseVersion == null
                        || parseUnsignedOrZero(this.databaseVersion) < parseUnsignedOrZero(o.version())) {
                    this.databaseVersion = o.version();
                }
            }
        }

        private static long parseUnsignedOrZero(String s) {
            try {
                return Long.parseUnsignedLong(s);
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
    }
}
