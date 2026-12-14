// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import liquibase.GlobalConfiguration;
import liquibase.Scope;
import liquibase.database.Database;
import liquibase.exception.DatabaseException;
import liquibase.exception.LockException;
import liquibase.lockservice.DatabaseChangeLogLock;
import liquibase.lockservice.LockService;
import liquibase.logging.Logger;
import liquibase.servicelocator.PrioritizedService;

/**
 * Liquibase {@link LockService} backed by an OliviaDB agent-state document in namespace {@code
 * [<prefix>, "lock"]}, key {@code "changelog"}.
 *
 * <p>Lock acquisition uses OliviaDB's atomic create-if-absent precondition ({@code expected_version =
 * 0} on {@code POST /v1/state/put}), so two concurrent Liquibase runners cannot both acquire the
 * lock. Releasing the lock deletes the document.
 */
public class OliviaDbLockService implements LockService {
    static final String LOCK_KEY = "changelog";
    static final String LOCK_SUB_NAMESPACE = "lock";

    private static final Logger LOG = Scope.getCurrentScope().getLog(OliviaDbLockService.class);

    private OliviaDbDatabase database;
    private boolean hasChangeLogLock;
    private Long changeLogLockWaitTime;
    private Long changeLogLockRecheckTime;
    private final String lockedBy;

    /** Zero-argument constructor required by Liquibase's {@link java.util.ServiceLoader}. */
    public OliviaDbLockService() {
        this.lockedBy = resolveLockedBy();
    }

    @Override
    public int getPriority() {
        return PrioritizedService.PRIORITY_DATABASE;
    }

    @Override
    public boolean supports(Database database) {
        return database instanceof OliviaDbDatabase;
    }

    @Override
    public void setDatabase(Database database) {
        if (database instanceof OliviaDbDatabase db) {
            this.database = db;
        }
    }

    @Override
    public void setChangeLogLockWaitTime(long changeLogLockWaitTime) {
        this.changeLogLockWaitTime = changeLogLockWaitTime;
    }

    @Override
    public void setChangeLogLockRecheckTime(long changeLogLockRecheckTime) {
        this.changeLogLockRecheckTime = changeLogLockRecheckTime;
    }

    @Override
    public boolean hasChangeLogLock() {
        return hasChangeLogLock;
    }

    @Override
    public void init() throws DatabaseException {
        requireDatabase().checkDatabaseConnection();
    }

    @Override
    public void waitForLock() throws LockException {
        boolean locked = false;
        long waitMillis = effectiveWaitTimeMillis();
        long recheckMillis = effectiveRecheckTimeMillis();
        long deadline = System.currentTimeMillis() + waitMillis;

        while (!locked && System.currentTimeMillis() <= deadline) {
            locked = acquireLock();
            if (!locked) {
                LOG.info("Waiting for OliviaDB changelog lock...");
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                try {
                    Thread.sleep(Math.min(recheckMillis, remaining));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new LockException("Interrupted while waiting for OliviaDB changelog lock", e);
                }
            }
        }
        if (!locked) {
            DatabaseChangeLogLock[] locks = listLocks();
            String holder =
                    locks.length > 0 ? locks[0].getLockedBy() + " since " + locks[0].getLockGranted() : "unknown";
            throw new LockException("Could not acquire OliviaDB changelog lock. Currently locked by " + holder);
        }
    }

    @Override
    public boolean acquireLock() throws LockException {
        if (hasChangeLogLock) {
            return true;
        }
        try {
            OliviaDbDatabase db = requireDatabase();
            OliviaDbClient client = db.client();
            List<String> ns = db.namespace(LOCK_SUB_NAMESPACE);
            long now = System.currentTimeMillis();
            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", 1);
            doc.put("locked", true);
            doc.put("lockGranted", now);
            doc.put("lockedBy", lockedBy);

            try {
                client.statePut(ns, LOCK_KEY, doc, null, 0L);
                hasChangeLogLock = true;
                LOG.info("Successfully acquired OliviaDB changelog lock");
                return true;
            } catch (OliviaDbException.ConflictException | OliviaDbException.PreconditionFailedException e) {
                // Another runner already created the lock document; check whether it is unlocked.
                JsonNode existing = client.stateGet(ns, LOCK_KEY);
                if (existing == null) {
                    return false;
                }
                JsonNode value = existing.path("value");
                if (value.path("locked").asBoolean(true)) {
                    return false;
                }
                long currentVersion = existing.path("version").asLong(-1L);
                if (currentVersion <= 0) {
                    return false;
                }
                try {
                    client.statePut(ns, LOCK_KEY, doc, null, currentVersion);
                    hasChangeLogLock = true;
                    LOG.info("Successfully acquired OliviaDB changelog lock");
                    return true;
                } catch (OliviaDbException.ConflictException | OliviaDbException.PreconditionFailedException retry) {
                    return false;
                }
            }
        } catch (DatabaseException | RuntimeException e) {
            throw new LockException("Failed to acquire OliviaDB changelog lock: " + e.getMessage(), e);
        }
    }

    @Override
    public void releaseLock() throws LockException {
        if (!hasChangeLogLock) {
            return;
        }
        try {
            OliviaDbDatabase db = requireDatabase();
            db.client().stateDelete(db.namespace(LOCK_SUB_NAMESPACE), LOCK_KEY, false);
            hasChangeLogLock = false;
            LOG.info("Successfully released OliviaDB changelog lock");
        } catch (DatabaseException | RuntimeException e) {
            throw new LockException("Failed to release OliviaDB changelog lock: " + e.getMessage(), e);
        }
    }

    @Override
    public DatabaseChangeLogLock[] listLocks() throws LockException {
        try {
            OliviaDbDatabase db = requireDatabase();
            JsonNode doc = db.client().stateGet(db.namespace(LOCK_SUB_NAMESPACE), LOCK_KEY);
            if (doc == null) {
                return new DatabaseChangeLogLock[0];
            }
            JsonNode value = doc.path("value");
            if (!value.path("locked").asBoolean(false)) {
                return new DatabaseChangeLogLock[0];
            }
            int id = value.path("id").asInt(1);
            Date granted = new Date(value.path("lockGranted").asLong(0L));
            String holder = value.path("lockedBy").asText("unknown");
            return new DatabaseChangeLogLock[] {new DatabaseChangeLogLock(id, granted, holder)};
        } catch (DatabaseException | RuntimeException e) {
            throw new LockException("Failed to list OliviaDB changelog locks: " + e.getMessage(), e);
        }
    }

    @Override
    public void forceReleaseLock() throws LockException, DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            db.client().stateDelete(db.namespace(LOCK_SUB_NAMESPACE), LOCK_KEY, false);
            hasChangeLogLock = false;
        } catch (RuntimeException e) {
            throw new LockException("Failed to force-release OliviaDB changelog lock: " + e.getMessage(), e);
        }
    }

    @Override
    public void reset() {
        hasChangeLogLock = false;
    }

    @Override
    public void destroy() throws DatabaseException {
        OliviaDbDatabase db = requireDatabase();
        try {
            db.client().stateDelete(db.namespace(LOCK_SUB_NAMESPACE), LOCK_KEY, false);
            hasChangeLogLock = false;
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to destroy OliviaDB changelog lock: " + e.getMessage(), e);
        }
    }

    private OliviaDbDatabase requireDatabase() throws DatabaseException {
        if (database == null) {
            throw new DatabaseException("OliviaDbLockService has no database attached");
        }
        return database;
    }

    private long effectiveWaitTimeMillis() {
        if (changeLogLockWaitTime != null) {
            return changeLogLockWaitTime;
        }
        Long minutes = GlobalConfiguration.CHANGELOGLOCK_WAIT_TIME.getCurrentValue();
        return (minutes == null ? 5L : minutes) * 60_000L;
    }

    private long effectiveRecheckTimeMillis() {
        if (changeLogLockRecheckTime != null) {
            return changeLogLockRecheckTime;
        }
        Long seconds = GlobalConfiguration.CHANGELOGLOCK_POLL_RATE.getCurrentValue();
        return (seconds == null ? 10L : seconds) * 1_000L;
    }

    private static String resolveLockedBy() {
        try {
            InetAddress local = InetAddress.getLocalHost();
            return local.getHostName() + " (" + local.getHostAddress() + ")";
        } catch (UnknownHostException e) {
            return "unknown";
        }
    }
}
