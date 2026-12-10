// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A small pool of native connections that connects again by itself.
 *
 * <p>Requests are spread over {@code size} connections in turn; a connection that has ended
 * (server restart, failover, network) is replaced by a new one on the next request, so one
 * {@link com.oliviadb.client.dsl.Db} lives across restarts. With several nodes the connector tries
 * them in order, starting with the last one that answered, which is how a client finds the new
 * primary after a failover.
 *
 * <p>What is sent again after a connection ended is decided by what could have happened to the
 * request: one that never left (the connection had ended before) is sent on a new connection, and
 * so is a read that got no answer. A write that was sent and got no answer is never sent again: it
 * fails with {@link OliviaDbException.OutcomeUnknownException}; read the data to find out whether
 * it was applied. A request that fails with a server's answer (conflict, not found, ...) is not
 * sent again.
 *
 * <p>The pool does not keep connections busy: it opens one only when a request needs it. Its
 * default size is 1 (one connection carries many concurrent requests; see {@link NativeClient}).
 */
public final class NativePool implements NativeTransport {
    private final Supplier<NativeClient> connector;
    private final NativeClient[] slots;
    private final Object[] locks;
    private final AtomicInteger next = new AtomicInteger();
    private volatile boolean closed;

    private NativePool(Supplier<NativeClient> connector, int size) {
        if (size < 1) {
            throw new IllegalArgumentException("a pool needs at least one connection, not " + size);
        }
        this.connector = connector;
        this.slots = new NativeClient[size];
        this.locks = new Object[size];
        for (int i = 0; i < size; i++) {
            locks[i] = new Object();
        }
    }

    /**
     * A pool of {@code size} connections made by {@code connector}, which is called whenever a
     * connection is needed (it may throw {@link UncheckedIOException} or {@link OliviaDbException}
     * when its server is not there).
     */
    public static NativePool of(Supplier<NativeClient> connector, int size) {
        return new NativePool(connector, size);
    }

    /**
     * A pool over plain TCP to {@code nodes} ({@code host:port} each, tried in order, the last one
     * that answered first).
     */
    public static NativePool tcp(List<String> nodes, String scheme, String credential, int size) {
        return of(inOrder(nodes, hp -> NativeClient.connectTcp(host(hp), port(hp), scheme, credential)), size);
    }

    /** As {@link #tcp}, over TLS ({@link NativeClient#connectTls(String, int, NativeClient.TlsOptions, String, String)}). */
    public static NativePool tls(
            List<String> nodes, NativeClient.TlsOptions tls, String scheme, String credential, int size) {
        return of(inOrder(nodes, hp -> NativeClient.connectTls(host(hp), port(hp), tls, scheme, credential)), size);
    }

    private static String host(String hp) {
        int i = hp.lastIndexOf(':');
        return i < 0 ? hp : hp.substring(0, i);
    }

    private static int port(String hp) {
        int i = hp.lastIndexOf(':');
        if (i < 0) {
            throw new IllegalArgumentException("a node is host:port, not " + hp);
        }
        return Integer.parseInt(hp.substring(i + 1));
    }

    /** A connector that tries the nodes in order, starting with the one that worked last. */
    private static Supplier<NativeClient> inOrder(List<String> nodes, Function<String, NativeClient> connect) {
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("no nodes");
        }
        List<String> ns = List.copyOf(nodes);
        AtomicInteger good = new AtomicInteger();
        return () -> {
            RuntimeException last = null;
            int start = good.get();
            for (int k = 0; k < ns.size(); k++) {
                int i = (start + k) % ns.size();
                try {
                    NativeClient c = connect.apply(ns.get(i));
                    good.set(i);
                    return c;
                } catch (UncheckedIOException | OliviaDbException e) {
                    last = e;
                }
            }
            throw last;
        };
    }

    /** The connection of slot {@code i}: the open one, or a new one in its place. */
    private NativeClient connection(int i) {
        if (closed) {
            throw OliviaDbException.unavailable("the pool is closed", null);
        }
        synchronized (locks[i]) {
            NativeClient c = slots[i];
            if (c == null || c.isClosed()) {
                if (c != null) {
                    c.close();
                }
                try {
                    c = connector.get();
                } catch (UncheckedIOException e) {
                    throw OliviaDbException.unavailable("no connection: " + e.getMessage(), e);
                }
                slots[i] = c;
            }
            return c;
        }
    }

    /** One request, sent again once on a new connection when the failure says it could not have been applied. */
    private <T> T call(Function<NativeClient, T> request) {
        int i = Math.floorMod(next.getAndIncrement(), slots.length);
        NativeClient c = connection(i);
        try {
            return request.apply(c);
        } catch (OliviaDbException.UnavailableException e) {
            // Unavailable: a write never left, or a read got no answer (the client's own errors,
            // marked retryable), or a refusal the server marked retryable. A refusal without that
            // mark (503, retryable false) was answered: it is thrown even when the server then
            // closed the connection. A connection that ended is replaced and the request goes
            // again; a timeout on a live connection is not retried.
            if (!c.isClosed() || !e.retryable()) {
                throw e;
            }
            return request.apply(connection(i));
        }
    }

    @Override
    public NativeClient.Rows get(String path, Map<String, String> params) {
        return call(c -> c.get(path, params));
    }

    @Override
    public NativeClient.Rows lookup(String index, Map<String, String> params) {
        return call(c -> c.lookup(index, params));
    }

    @Override
    public NativeClient.Rows search(String aggregate, JsonNode body) {
        return call(c -> c.search(aggregate, body));
    }

    @Override
    public NativeClient.Ack write(String method, String path, JsonNode body) {
        return call(c -> c.write(method, path, body));
    }

    @Override
    public NativeClient.Ack txn(JsonNode body) {
        return call(c -> c.txn(body));
    }

    @Override
    public List<String[]> layoutFields(String layout) {
        for (NativeClient c : slots.clone()) {
            List<String[]> f = c == null ? null : c.layoutFields(layout);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    /** The stream runs on one connection; a pool does not resume it on another after a restart. */
    @Override
    public NativeClient.Changes changes(List<String> paths, String from) {
        return call(c -> c.changes(paths, from));
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    /** The number of connections open now (for tests and health checks). */
    public int open() {
        int n = 0;
        for (NativeClient c : slots.clone()) {
            if (c != null && !c.isClosed()) {
                n++;
            }
        }
        return n;
    }

    @Override
    public void close() {
        closed = true;
        List<NativeClient> cs = new ArrayList<>();
        for (int i = 0; i < slots.length; i++) {
            synchronized (locks[i]) {
                if (slots[i] != null) {
                    cs.add(slots[i]);
                    slots[i] = null;
                }
            }
        }
        cs.forEach(NativeClient::close);
    }
}
