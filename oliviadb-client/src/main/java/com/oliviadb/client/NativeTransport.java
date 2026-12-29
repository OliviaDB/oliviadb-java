// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * What the typed client ({@link com.oliviadb.client.dsl.Db}) needs of a native connection: the
 * requests of the native protocol. {@link NativeClient} is one connection; {@link NativePool}
 * spreads requests over several connections, opens a new one when one has ended and follows the
 * nodes in order. The typed client takes this interface, so the application does not rebuild it
 * after a restart.
 */
public interface NativeTransport extends AutoCloseable {
    /** A node, tree or listing ({@code GET}). */
    NativeClient.Rows get(String path, Map<String, String> params);

    /** A lookup in an index. */
    NativeClient.Rows lookup(String index, Map<String, String> params);

    /**
     * A {@code count=true} read of a listing ({@code lookup} false) or an index: the JSON answer
     * (a count is not rows on the native protocol).
     */
    default JsonNode count(boolean lookup, String path, Map<String, String> params) {
        throw new UnsupportedOperationException("this transport does not read counts");
    }

    /**
     * A layout of the server's registry by its id ({@code sha256:...}), {@code GET /v1/layouts/{id}}:
     * a {@link com.oliviadb.client.OliviaDbException.NotFoundException} when the server has none.
     */
    default NativeClient.Ack layoutGet(String id) {
        throw new UnsupportedOperationException("this transport does not read layouts");
    }

    /**
     * {@code GET /v1/find/{type}}: a node type asked by the value of its fields, the server choosing
     * the index (OliviaDB/oliviadb#114).
     */
    default NativeClient.Ack find(String type, List<String> by, List<String> key, Map<String, String> params) {
        throw new UnsupportedOperationException("this transport does not find");
    }

    /**
     * The data catalog ({@code GET /v1/data/catalog}, route {@code CATALOG}, capability {@code catalog.native}). A
     * transport written before it has none.
     */
    default NativeClient.Ack catalog() {
        throw new UnsupportedOperationException("this transport does not read the data catalog");
    }

    /** A search of an aggregate. */
    NativeClient.Rows search(String aggregate, JsonNode body);

    /** A write ({@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}). */
    NativeClient.Ack write(String method, String path, JsonNode body);

    /** A write under an idempotency key (parameter {@code idempotency-key}). */
    default NativeClient.Ack write(String method, String path, JsonNode body, String key) {
        throw new UnsupportedOperationException("this transport cannot send an idempotency key");
    }

    /** A write under a transaction handle (parameter {@code txn-id}, capability {@code txn.id}). */
    default NativeClient.Ack writeHandled(String method, String path, JsonNode body, String txnId) {
        throw new UnsupportedOperationException("this transport cannot send a transaction handle");
    }

    /** A transaction. */
    NativeClient.Ack txn(JsonNode body);

    /** {@code POST /v1/aggregates:batchGet}: several nodes in one snapshot (a read). */
    NativeClient.Ack batchGet(JsonNode body);

    /** {@code POST /v1/vector-search/{index}} (a read). A transport written before it has none. */
    default NativeClient.Ack vectorSearch(String index, JsonNode body) {
        throw new UnsupportedOperationException("vectorSearch");
    }

    /**
     * Asynchronous requests. The built-in transports use native multiplexing; implementations
     * predating this API may override these defaults to avoid an executor wrapping a blocking call.
     */
    default CompletableFuture<NativeClient.Rows> getAsync(String path, Map<String, String> params) {
        return blocking(() -> get(path, params));
    }

    /** Asynchronously queries secondary index {@code index} with parameters {@code params}. */
    default CompletableFuture<NativeClient.Rows> lookupAsync(String index, Map<String, String> params) {
        return blocking(() -> lookup(index, params));
    }

    /** Asynchronously finds nodes of {@code type} matching fields {@code by} and values {@code key}. */
    default CompletableFuture<NativeClient.Ack> findAsync(
            String type, List<String> by, List<String> key, Map<String, String> params) {
        return blocking(() -> find(type, by, key, params));
    }

    /** Asynchronously executes a full-text search on {@code aggregate}. */
    default CompletableFuture<NativeClient.Rows> searchAsync(String aggregate, JsonNode body) {
        return blocking(() -> search(aggregate, body));
    }

    /** Asynchronously sends a transaction request over the native protocol. */
    default CompletableFuture<NativeClient.Ack> txnAsync(JsonNode body) {
        return blocking(() -> txn(body));
    }

    private static <T> CompletableFuture<T> blocking(Supplier<T> request) {
        return CompletableFuture.supplyAsync(request, com.oliviadb.client.internal.Async.SOCKET_IO);
    }

    /** The fields of a writer layout a descriptor of this transport described, or null. */
    List<String[]> layoutFields(String layout);

    /** The change stream's records as they come, until the returned stream is closed. */
    NativeClient.Changes changes(List<String> paths, String from);

    /**
     * As {@link #changes(List, String)}, holding at most {@code buffer} records that have not been
     * taken (spec {@code sdk-dsl.md} 8). An implementation that does not override it keeps its own
     * bound.
     */
    default NativeClient.Changes changes(List<String> paths, String from, int buffer) {
        return changes(paths, from);
    }

    /**
     * A cold change publisher with a bounded buffer (frames per subscription). Built-in clients
     * isolate demand, delivery and cancellation by stream. Implementations without a native
     * publisher may continue to use {@link #changes}.
     */
    default <T> java.util.concurrent.Flow.Publisher<T> changesPublisher(
            List<String> paths, String from, int capacity, java.util.function.Function<NativeClient.Change, T> decode) {
        throw new UnsupportedOperationException("this native transport does not support Flow change streams");
    }

    /** Whether no request can succeed any more (a pool: it is closed). */
    boolean isClosed();

    @Override
    void close();
}
