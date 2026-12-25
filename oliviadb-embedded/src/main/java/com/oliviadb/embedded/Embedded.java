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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The aggregate engine in this JVM, as H2 or SQLite are for relational code: one store (a temporary
 * directory, removed by {@link #close}, or when the JVM ends) with the schema it was opened with, a tenant of its own per
 * {@link #freshTenant}, no socket and no server process. For tests and tools: no TLS, no high
 * availability, never a network listener.
 *
 * <pre>{@code
 * try (Embedded store = Embedded.open(schemaSource)) {
 *     EmbeddedClient client = store.freshTenant("svc");
 *     client.loadNdjson(seed);
 *     Db db = new Db(client); // the generated typed code runs unchanged
 * }
 * }</pre>
 *
 * <p>The library is {@code liboliviadb_embedded_jni} (see {@code Native}); one store is safe for
 * concurrent requests.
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

    private final long handle;
    private volatile boolean closed;

    private Embedded(long handle) {
        this.handle = handle;
    }

    /** Opens a store for the schema source; {@link EmbeddedException} when the schema is refused. */
    public static Embedded open(String schema) {
        Objects.requireNonNull(schema, "schema");
        try {
            Native.load();
        } catch (UnsatisfiedLinkError e) {
            EmbeddedException failed = new EmbeddedException(e.getMessage());
            failed.initCause(e);
            throw failed;
        }
        removeStaleStores(Path.of(System.getProperty("java.io.tmpdir")), Instant.now());
        long h = Native.open(schema);
        if (h == 0) {
            throw new EmbeddedException(Native.lastError());
        }
        Embedded store = new Embedded(h);
        OPEN.add(store);
        return store;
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
        if (closed) {
            throw new EmbeddedException("the embedded store is closed");
        }
        return handle;
    }

    /** A client of {@code tenant} acting as {@code principal} (a service of the schema's profiles). */
    public EmbeddedClient client(String tenant, String principal) {
        return new EmbeddedClient(this, Objects.requireNonNull(tenant), Objects.requireNonNull(principal));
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

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            OPEN.remove(this);
            Native.close(handle);
        }
    }
}
