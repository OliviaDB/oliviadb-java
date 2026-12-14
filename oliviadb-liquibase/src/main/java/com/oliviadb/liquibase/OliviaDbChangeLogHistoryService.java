// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import liquibase.ChecksumVersion;
import liquibase.ContextExpression;
import liquibase.Labels;
import liquibase.change.CheckSum;
import liquibase.changelog.AbstractChangeLogHistoryService;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.RanChangeSet;
import liquibase.database.Database;
import liquibase.exception.DatabaseException;
import liquibase.exception.LiquibaseException;
import liquibase.servicelocator.PrioritizedService;
import liquibase.util.LiquibaseUtil;

/**
 * Liquibase {@link liquibase.changelog.ChangeLogHistoryService} backed by OliviaDB agent state in
 * namespace {@code [<prefix>, "changelog"]}.
 *
 * <p>Each executed {@link ChangeSet} is stored as one JSON document keyed by the SHA-256 hex digest
 * of its Liquibase identity {@code (changeLog, id, author)}, preserving execution order, checksums,
 * tags, contexts, labels, comments, and deployment ids without adding any tables or aggregates to
 * the application's {@code .olv} schema.
 */
public class OliviaDbChangeLogHistoryService extends AbstractChangeLogHistoryService {
    static final String CHANGELOG_SUB_NAMESPACE = "changelog";
    static final String SCHEMA_SUB_NAMESPACE = "schema";

    private List<RanChangeSet> ranChangeSetList;
    private Integer lastChangeSetSequenceValue;

    /** Zero-argument constructor required by Liquibase's {@link java.util.ServiceLoader}. */
    public OliviaDbChangeLogHistoryService() {}

    @Override
    public int getPriority() {
        return PrioritizedService.PRIORITY_DATABASE;
    }

    @Override
    public boolean supports(Database database) {
        return database instanceof OliviaDbDatabase;
    }

    @Override
    public void init() throws DatabaseException {
        requireDatabase().checkDatabaseConnection();
    }

    @Override
    public void reset() {
        super.reset();
        ranChangeSetList = null;
        lastChangeSetSequenceValue = null;
    }

    @Override
    public boolean isDatabaseChecksumsCompatible() {
        return true;
    }

    @Override
    public List<RanChangeSet> getRanChangeSets() throws DatabaseException {
        if (ranChangeSetList != null) {
            return ranChangeSetList;
        }
        OliviaDbDatabase db = requireDatabase();
        List<RanChangeSet> result = new ArrayList<>();
        try {
            for (JsonNode item : db.client().stateListAll(db.namespace(CHANGELOG_SUB_NAMESPACE), false)) {
                JsonNode val = item.path("value");
                if (val.isObject()) {
                    result.add(fromJson(val));
                }
            }
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to read OliviaDB changelog history: " + e.getMessage(), e);
        }
        result.sort(Comparator.comparingInt((RanChangeSet r) -> r.getOrderExecuted() == null ? 0 : r.getOrderExecuted())
                .thenComparing(r -> r.getDateExecuted() == null ? new Date(0L) : r.getDateExecuted()));
        ranChangeSetList = result;
        return result;
    }

    @Override
    public void setExecType(ChangeSet changeSet, ChangeSet.ExecType execType) throws DatabaseException {
        if (execType == ChangeSet.ExecType.FAILED || execType == ChangeSet.ExecType.SKIPPED) {
            return;
        }
        OliviaDbDatabase db = requireDatabase();
        try {
            int order = nextSequenceValueInternal();
            Date now = new Date();
            CheckSum checkSum = changeSet.generateCheckSum(ChecksumVersion.latest());
            String deploymentId = getDeploymentId();
            String version = LiquibaseUtil.getBuildVersion();

            RanChangeSet ran = new RanChangeSet(
                    changeSet.getFilePath(),
                    changeSet.getId(),
                    changeSet.getAuthor(),
                    checkSum,
                    now,
                    null,
                    execType,
                    changeSet.getDescription(),
                    changeSet.getComments(),
                    changeSet.getContextFilter(),
                    changeSet.getLabels(),
                    deploymentId,
                    changeSet.getStoredFilePath());
            ran.setOrderExecuted(order);
            ran.setLiquibaseVersion(version);

            String key = changeSetKey(changeSet.getFilePath(), changeSet.getId(), changeSet.getAuthor());
            db.client().statePut(db.namespace(CHANGELOG_SUB_NAMESPACE), key, toJson(ran), null, null);
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException(
                    "Failed to record changeset " + changeSet.toString(false) + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void removeFromHistory(ChangeSet changeSet) throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            String key = changeSetKey(changeSet.getFilePath(), changeSet.getId(), changeSet.getAuthor());
            db.client().stateDelete(db.namespace(CHANGELOG_SUB_NAMESPACE), key, false);
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException(
                    "Failed to remove changeset " + changeSet.toString(false) + " from history: " + e.getMessage(), e);
        }
    }

    @Override
    public void replaceChecksum(ChangeSet changeSet) throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            List<String> ns = db.namespace(CHANGELOG_SUB_NAMESPACE);
            String key = changeSetKey(changeSet.getFilePath(), changeSet.getId(), changeSet.getAuthor());
            JsonNode doc = db.client().stateGet(ns, key);
            if (doc == null) {
                return;
            }
            RanChangeSet ran = fromJson(doc.path("value"));
            ran.setLastCheckSum(changeSet.generateCheckSum(ChecksumVersion.latest()));
            db.client().statePut(ns, key, toJson(ran), null, null);
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException(
                    "Failed to replace checksum for " + changeSet.toString(false) + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void replaceFilePath(ChangeSet changeSet, String newFilePath) throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            List<String> ns = db.namespace(CHANGELOG_SUB_NAMESPACE);
            String oldKey = changeSetKey(changeSet.getFilePath(), changeSet.getId(), changeSet.getAuthor());
            JsonNode doc = db.client().stateGet(ns, oldKey);
            if (doc == null) {
                return;
            }
            RanChangeSet ran = fromJson(doc.path("value"));
            ran.setChangeLog(newFilePath);
            ran.setStoredChangeLog(newFilePath);
            String newKey = changeSetKey(newFilePath, changeSet.getId(), changeSet.getAuthor());
            db.client().statePut(ns, newKey, toJson(ran), null, null);
            if (!oldKey.equals(newKey)) {
                db.client().stateDelete(ns, oldKey, false);
            }
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException(
                    "Failed to replace file path for " + changeSet.toString(false) + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int getNextSequenceValue() throws LiquibaseException {
        return nextSequenceValueInternal();
    }

    @Override
    public void tag(String tagString) throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        List<RanChangeSet> ran = getRanChangeSets();
        try {
            List<String> ns = db.namespace(CHANGELOG_SUB_NAMESPACE);
            if (ran.isEmpty()) {
                RanChangeSet sentinel = new RanChangeSet(
                        "null",
                        "tag-" + tagString,
                        "liquibase",
                        CheckSum.compute("tag:" + tagString),
                        new Date(),
                        tagString,
                        ChangeSet.ExecType.EXECUTED,
                        "Tag Database",
                        "",
                        null,
                        null,
                        getDeploymentId(),
                        "null");
                sentinel.setOrderExecuted(nextSequenceValueInternal());
                sentinel.setLiquibaseVersion(LiquibaseUtil.getBuildVersion());
                String key = changeSetKey(sentinel.getChangeLog(), sentinel.getId(), sentinel.getAuthor());
                db.client().statePut(ns, key, toJson(sentinel), null, null);
            } else {
                RanChangeSet last = ran.get(ran.size() - 1);
                last.setTag(tagString);
                String key = changeSetKey(last.getChangeLog(), last.getId(), last.getAuthor());
                db.client().statePut(ns, key, toJson(last), null, null);
            }
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to tag OliviaDB changelog history: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean tagExists(String tag) throws DatabaseException {
        if (tag == null) {
            return false;
        }
        for (RanChangeSet r : getRanChangeSets()) {
            if (tag.equals(r.getTag())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void clearAllCheckSums() throws LiquibaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            List<String> ns = db.namespace(CHANGELOG_SUB_NAMESPACE);
            OliviaDbClient client = db.client();
            List<JsonNode> items = new ArrayList<>();
            for (JsonNode item : client.stateListAll(ns, false)) {
                items.add(item);
            }
            for (JsonNode item : items) {
                String key = item.path("key").asText();
                RanChangeSet ran = fromJson(item.path("value"));
                ran.setLastCheckSum(null);
                client.statePut(ns, key, toJson(ran), null, null);
            }
            ranChangeSetList = null;
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to clear checksums in OliviaDB: " + e.getMessage(), e);
        }
    }

    @Override
    public void destroy() throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            OliviaDbClient client = db.client();
            deleteNamespace(client, db.namespace(CHANGELOG_SUB_NAMESPACE));
            deleteNamespace(client, db.namespace(SCHEMA_SUB_NAMESPACE));
            reset();
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to destroy OliviaDB changelog history: " + e.getMessage(), e);
        }
    }

    private int nextSequenceValueInternal() throws DatabaseException {
        if (lastChangeSetSequenceValue == null) {
            int max = 0;
            for (RanChangeSet r : getRanChangeSets()) {
                if (r.getOrderExecuted() != null && r.getOrderExecuted() > max) {
                    max = r.getOrderExecuted();
                }
            }
            lastChangeSetSequenceValue = max;
        }
        lastChangeSetSequenceValue += 1;
        return lastChangeSetSequenceValue;
    }

    private static void deleteNamespace(OliviaDbClient client, List<String> ns) {
        List<String> keys = new ArrayList<>();
        for (JsonNode item : client.stateListAll(ns, false)) {
            keys.add(item.path("key").asText());
        }
        for (String key : keys) {
            client.stateDelete(ns, key, false);
        }
    }

    private OliviaDbDatabase requireDatabase() throws DatabaseException {
        if (getDatabase() instanceof OliviaDbDatabase db) {
            return db;
        }
        throw new DatabaseException("OliviaDbChangeLogHistoryService requires an OliviaDbDatabase");
    }

    static String changeSetKey(String changeLog, String id, String author) {
        String raw = (changeLog == null ? "" : changeLog)
                + "\0"
                + (id == null ? "" : id)
                + "\0"
                + (author == null ? "" : author);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Map<String, Object> toJson(RanChangeSet r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("changeLog", r.getChangeLog());
        m.put("storedChangeLog", r.getStoredChangeLog() == null ? r.getChangeLog() : r.getStoredChangeLog());
        m.put("id", r.getId());
        m.put("author", r.getAuthor());
        m.put("md5sum", r.getLastCheckSum() == null ? null : r.getLastCheckSum().toString());
        m.put(
                "dateExecuted",
                r.getDateExecuted() == null ? 0L : r.getDateExecuted().getTime());
        m.put("orderExecuted", r.getOrderExecuted() == null ? 0 : r.getOrderExecuted());
        m.put(
                "execType",
                r.getExecType() == null
                        ? ChangeSet.ExecType.EXECUTED.name()
                        : r.getExecType().name());
        m.put("description", r.getDescription());
        m.put("comments", r.getComments());
        m.put("tag", r.getTag());
        m.put(
                "contexts",
                r.getContextExpression() == null || r.getContextExpression().isEmpty()
                        ? null
                        : r.getContextExpression().getOriginalString());
        m.put(
                "labels",
                r.getLabels() == null || r.getLabels().isEmpty()
                        ? null
                        : r.getLabels().toString());
        m.put("deploymentId", r.getDeploymentId());
        m.put("liquibaseVersion", r.getLiquibaseVersion());
        return m;
    }

    private static RanChangeSet fromJson(JsonNode n) {
        String changeLog = textOrNull(n, "changeLog");
        String storedChangeLog = textOrNull(n, "storedChangeLog");
        String id = textOrNull(n, "id");
        String author = textOrNull(n, "author");
        String md5 = textOrNull(n, "md5sum");
        CheckSum checkSum = md5 == null ? null : CheckSum.parse(md5);
        Date dateExecuted = new Date(n.path("dateExecuted").asLong(0L));
        String tag = textOrNull(n, "tag");
        String execTypeRaw = textOrNull(n, "execType");
        ChangeSet.ExecType execType =
                execTypeRaw == null ? ChangeSet.ExecType.EXECUTED : ChangeSet.ExecType.valueOf(execTypeRaw);
        String description = textOrNull(n, "description");
        String comments = textOrNull(n, "comments");
        String contexts = textOrNull(n, "contexts");
        String labels = textOrNull(n, "labels");
        String deploymentId = textOrNull(n, "deploymentId");

        RanChangeSet r = new RanChangeSet(
                changeLog,
                id,
                author,
                checkSum,
                dateExecuted,
                tag,
                execType,
                description,
                comments,
                contexts == null ? new ContextExpression() : new ContextExpression(contexts),
                labels == null ? new Labels() : new Labels(labels),
                deploymentId,
                storedChangeLog == null ? changeLog : storedChangeLog);
        r.setOrderExecuted(n.path("orderExecuted").asInt(0));
        r.setLiquibaseVersion(textOrNull(n, "liquibaseVersion"));
        return r;
    }

    private static String textOrNull(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}
