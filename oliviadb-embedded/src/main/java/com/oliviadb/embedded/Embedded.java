// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * OliviaDB in this JVM, as H2 or SQLite are for relational code: no socket, no server process, never a
 * network listener (core {@code docs/embedded-database.md}).
 *
 * <p>A database on disk, which stays, in the layout of a server's data directory:
 *
 * <pre>{@code
 * try (Embedded db = Embedded.openAt(Path.of("ledger.db"), schemaSource)) {
 *     EmbeddedClient client = db.client("acme", "svc"); // tenant, principal
 *     client.request("POST", "/v1/aggregates/Account/A1", Map.of("fields", Map.of("balance", "10.50")));
 * }
 * }</pre>
 *
 * <p>A temporary database for tests, one tenant per {@link #freshTenant}, removed by {@link #close} or
 * when the JVM ends:
 *
 * <pre>{@code
 * try (Embedded store = Embedded.open(schemaSource)) {
 *     EmbeddedClient client = store.freshTenant("svc");
 *     client.loadNdjson(seed);
 *     Db db = new Db(client); // the generated typed code runs unchanged
 * }
 * }</pre>
 *
 * <p>The library is {@code liboliviadb_embedded_jni} (see {@code Native}). One database serves any number
 * of threads, and no monitor is held during a call. A call is native code: it keeps a virtual thread on its
 * carrier until it returns.
 *
 * {@snippet :
 * import com.oliviadb.embedded.Embedded;
 * import com.oliviadb.embedded.EmbeddedClient;
 * import java.util.Map;
 * try (Embedded store = Embedded.open("aggregate Account { key id: string; balance: decimal(18, 2); }")) {
 *     EmbeddedClient client = store.freshTenant("svc");
 *     client.request("POST", "/v1/aggregates/Account/A1", Map.of("fields", Map.of("balance", "10.50")));
 * }
 * }
 */
public final class Embedded implements AutoCloseable {
    // A store is a directory oliviadb-embedded-<pid>-<n> of the temporary directory (made by the library),
    // removed by close(). A store still open when the JVM ends (a test that failed before its cleanup) is
    // closed by a shutdown hook; a killed process cannot run one, so open() removes the directories of
    // processes that no longer run, once they have not been written for STALE (OliviaDB/oliviadb#622).
    // The age keeps a store of a process in another PID namespace (a container that shares the temporary
    // directory) that is in use.
    private static final Set<Embedded> OPEN = ConcurrentHashMap.newKeySet();
    private static final Pattern STORE_DIR = Pattern.compile("oliviadb-embedded-(\\d+)-\\d+");
    static final Duration STALE = Duration.ofMinutes(10);

    static {
        Runtime.getRuntime()
                .addShutdownHook(new Thread(() -> OPEN.forEach(Embedded::closeQuietly), "oliviadb-embedded-close"));
    }

    /** What {@link #openAt} may do. */
    public enum Mode {
        /** The directory is missing or empty. */
        CREATE,
        /** The database is there. */
        OPEN,
        /** Either. */
        OPEN_OR_CREATE
    }

    /** When an acknowledged commit is on disk. A killed process loses nothing with either. */
    public enum Durability {
        /** Before the call returns. */
        SYNCED,
        /**
         * Not synced: a crash of the system or a power failure can lose acknowledged writes and can leave a
         * database that does not open.
         */
        MAY_LOSE_DATA_ON_POWER_FAILURE
    }

    private final long handle;
    private final AtomicBoolean closed = new AtomicBoolean();

    private Embedded(long handle) {
        this.handle = handle;
    }

    /** Opens a store for the schema source; {@link EmbeddedException} when the schema is refused. */
    public static Embedded open(String schema) {
        Objects.requireNonNull(schema, "schema");
        load();
        removeStaleStores(Path.of(System.getProperty("java.io.tmpdir")), Instant.now());
        long h = Native.open(schema);
        if (h == 0) {
            throw new EmbeddedException(Native.lastError());
        }
        return opened(h);
    }

    /** {@link #openAt(Path, String, Mode, Durability)}: open or create, synced. */
    public static Embedded openAt(Path directory, String schema) {
        return openAt(directory, schema, Mode.OPEN_OR_CREATE, Durability.SYNCED);
    }

    /**
     * Opens the database in {@code directory}, the data directory of {@code oliviadb-server}. A refusal
     * (another schema, a newer format, a damaged store, a database in use) is an {@link EmbeddedException}
     * and changes no file.
     */
    public static Embedded openAt(Path directory, String schema, Mode mode, Durability durability) {
        Objects.requireNonNull(schema, "schema");
        String dir = directory.toAbsolutePath().toString();
        load();
        long h = Native.openAt(dir, schema, mode.ordinal(), durability.ordinal());
        if (h == 0) {
            throw new EmbeddedException(Native.lastError());
        }
        return opened(h);
    }

    /** Makes the new data directory {@code directory} from the backup in {@code backup}. */
    public static void restoreBackup(Path backup, Path directory) {
        load();
        String from = backup.toAbsolutePath().toString();
        String to = directory.toAbsolutePath().toString();
        if (Native.restore(from, to) != 0) {
            throw new EmbeddedException(Native.lastError());
        }
    }

    private static void load() {
        try {
            Native.load();
        } catch (UnsatisfiedLinkError e) {
            EmbeddedException failed = new EmbeddedException(e.getMessage());
            failed.initCause(e);
            throw failed;
        }
    }

    private static Embedded opened(long handle) {
        Embedded store = new Embedded(handle);
        OPEN.add(store);
        return store;
    }

    /**
     * The administrator of this database: erasure of a data subject, backup, release of history. A client
     * of {@link #client} has no such rights.
     */
    public Admin admin() {
        return new Admin();
    }

    /** The administrator of a database ({@link #admin()}). */
    public final class Admin {
        private Admin() {}

        /**
         * A client with the admin scope. The erasure of a data subject is confirmed by a second
         * administrator, as on a server.
         */
        public EmbeddedClient client(String tenant, String principal) {
            return new EmbeddedClient(
                    Embedded.this, Objects.requireNonNull(tenant), Objects.requireNonNull(principal), true);
        }

        /** Copies the open database to {@code directory}, which must not exist. */
        public void backup(Path directory) {
            if (Native.backup(handle(), directory.toAbsolutePath().toString()) != 0) {
                throw new EmbeddedException(Native.lastError());
            }
        }

        /** Releases old history now: empty when done, else why nothing may be released yet. */
        public Optional<String> releaseHistory() {
            int rc = Native.releaseHistory(handle());
            if (rc < 0) {
                throw new EmbeddedException(Native.lastError());
            }
            return rc == 0 ? Optional.empty() : Optional.of(Native.lastError());
        }
    }

    /**
     * Removes the store directories that a killed process left behind in {@code dir}: those of a process
     * that no longer runs and that have not been written for ten minutes. Best effort; returns how many.
     */
    static int removeStaleStores(Path dir, Instant now) {
        int removed = 0;
        try (Stream<Path> entries = Files.list(dir)) {
            for (Path p : (Iterable<Path>) entries::iterator) {
                Matcher m = STORE_DIR.matcher(p.getFileName().toString());
                if (!m.matches() || ProcessHandle.of(Long.parseLong(m.group(1))).isPresent()) {
                    continue;
                }
                try {
                    BasicFileAttributes a =
                            Files.readAttributes(p, BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    if (!a.isDirectory()
                            || now.isBefore(a.lastModifiedTime().toInstant().plus(STALE))) {
                        continue;
                    }
                    try (Stream<Path> all = Files.walk(p)) {
                        all.sorted(Comparator.reverseOrder())
                                .forEach(f -> f.toFile().delete());
                    }
                    if (!Files.exists(p)) {
                        removed++;
                    }
                } catch (IOException | RuntimeException e) {
                    // another user's, or gone already: leave it
                }
            }
        } catch (IOException | RuntimeException e) {
            return removed;
        }
        return removed;
    }

    private void closeQuietly() {
        try {
            close();
        } catch (RuntimeException e) {
            // the JVM is ending
        }
    }

    /** Whether the library can be loaded here (for tests that skip without it). */
    public static boolean available() {
        try {
            Native.load();
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    long handle() {
        if (closed.get()) {
            throw new EmbeddedException("the database is closed");
        }
        return handle;
    }

    /** A client of {@code tenant} acting as {@code principal} (a service of the schema's profiles). */
    public EmbeddedClient client(String tenant, String principal) {
        return new EmbeddedClient(this, Objects.requireNonNull(tenant), Objects.requireNonNull(principal), false);
    }

    /** A client of a tenant no request has used. */
    public EmbeddedClient freshTenant(String principal) {
        String t = Native.freshTenant(handle());
        if (t == null) {
            throw new EmbeddedException(Native.lastError());
        }
        return client(t, principal);
    }

    /** Where the library came from ("property", "environment", "jar", "library path"). */
    public static String librarySource() {
        return Native.source();
    }

    /**
     * Waits for the calls in progress and closes. A database on disk keeps its files, a temporary one is
     * removed. Closing twice does nothing. A database that is not closed is closed when the JVM ends; a
     * killed process loses nothing that was acknowledged.
     */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            OPEN.remove(this);
            if (Native.shutdown(handle) != 0) {
                throw new EmbeddedException(Native.lastError());
            }
        }
    }
}
