// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import java.util.Objects;

/**
 * The aggregate engine in this JVM, as H2 or SQLite are for relational code: one store (a temporary
 * directory, removed by {@link #close}) with the schema it was opened with, a tenant of its own per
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
            throw new EmbeddedException(e.getMessage());
        }
        long h = Native.open(schema);
        if (h == 0) {
            throw new EmbeddedException(Native.lastError());
        }
        return new Embedded(h);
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
            Native.close(handle);
        }
    }
}
