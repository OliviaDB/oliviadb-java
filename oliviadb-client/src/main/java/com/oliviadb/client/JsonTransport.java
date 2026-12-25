// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Where the typed requests of {@code com.oliviadb.client.dsl.Db} go when they are HTTP-shaped: a
 * method, a path of the network API and a JSON body, answered with the JSON of the answer. {@link
 * OliviaDbClient} sends them over HTTP; the embedded mode ({@code oliviadb-embedded}) answers them
 * in the process. A refusal is an {@link OliviaDbException} with the status and problem document.
 */
public interface JsonTransport {
    /**
     * One request: {@code body} is a JSON value (a {@link JsonNode} or any object Jackson writes) or
     * null; returns the answer's JSON.
     */
    JsonNode request(String method, String path, Object body);

    /**
     * A write under an idempotency key (header {@code Idempotency-Key}). A transport that cannot send the header
     * leaves this out, and a keyed one-node write on it is refused.
     */
    default JsonNode requestKeyed(String method, String path, Object body, String key) {
        throw new UnsupportedOperationException("this transport cannot send an idempotency key");
    }

    /**
     * A write under a transaction handle (header {@code OliviaDB-Txn-Id}, capability {@code txn.id}). A
     * transport that cannot send the header leaves this out, and a one-node write with a handle is refused.
     */
    default JsonNode requestHandled(String method, String path, Object body, String txnId) {
        throw new UnsupportedOperationException("this transport cannot send a transaction handle");
    }

    /**
     * The same request as a future. The default answers on the calling thread (an in-process
     * transport has no exchange to wait for) and completes the future with the answer or the
     * exception.
     */
    default java.util.concurrent.CompletableFuture<JsonNode> requestAsync(String method, String path, Object body) {
        var result = new java.util.concurrent.CompletableFuture<JsonNode>();
        try {
            result.complete(request(method, path, body));
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
        }
        return result;
    }
}
