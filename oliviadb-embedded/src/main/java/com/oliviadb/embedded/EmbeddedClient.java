// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * A tenant of an {@link Embedded} database as one principal. It answers the network API's routes
 * as the server does (status, body, version), so {@code new Db(client)} runs the typed code
 * unchanged. A refusal is the {@link OliviaDbException} subclass the HTTP client throws for the status
 * ({@code NotFoundException}, {@code ConflictException}, ...). There are no event streams: {@code GET
 * /v1/changes} answers one batch.
 */
public final class EmbeddedClient implements JsonTransport {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Embedded store;
    private final String tenant;
    private final String principal;

    private final boolean admin;

    EmbeddedClient(Embedded store, String tenant, String principal, boolean admin) {
        this.admin = admin;
        this.store = store;
        this.tenant = tenant;
        this.principal = principal;
    }

    /** Returns the tenant identifier bound to this embedded client. */
    public String tenant() {
        return tenant;
    }

    /** One request as the answer: the status (a refusal too) and the JSON text of the body. */
    public Answer exchange(String method, String path, Object body) {
        String text;
        try {
            text = body == null ? null : body instanceof String s ? s : JSON.writeValueAsString(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int[] status = new int[1];
        String out = admin
                ? Native.adminRequest(store.handle(), tenant, principal, method, path, text, status)
                : Native.request(store.handle(), tenant, principal, method, path, text, status);
        if (out == null) {
            throw new EmbeddedException(Native.lastError());
        }
        return new Answer(status[0], out);
    }

    /** The status and the body of an answer. */
    public record Answer(int status, String body) {}

    @Override
    public JsonNode request(String method, String path, Object body) {
        Answer a = exchange(method, path, body);
        JsonNode v;
        try {
            v = JSON.readTree(a.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (a.status() < 200 || a.status() >= 300) {
            throw OliviaDbException.of(a.status(), v);
        }
        return v;
    }

    /** A write under an idempotency key: a repeat answers the stored result and writes nothing. */
    @Override
    public JsonNode requestKeyed(String method, String path, Object body, String key) {
        return request(method, with(path, "idempotency-key", key), body);
    }

    /** A write under a transaction handle the caller made. */
    @Override
    public JsonNode requestHandled(String method, String path, Object body, String txnId) {
        return request(method, with(path, "txn-id", txnId), body);
    }

    /** A call in process has no headers: the server takes these as parameters of the path too. */
    private static String with(String path, String parameter, String header) {
        // as a server reads a header's value: without the spaces and tabs around it
        String value = header.replaceAll("^[ \\t]+|[ \\t]+$", "");
        String encoded = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
        return path + (path.contains("?") ? "&" : "?") + parameter + "=" + encoded;
    }

    /** Loads NDJSON operations (one JSON object per line, as the testkit fixtures); their number. */
    public long loadNdjson(String text) {
        long n = Native.loadNdjson(store.handle(), tenant, principal, text);
        if (n < 0) {
            throw new EmbeddedException(Native.lastError());
        }
        return n;
    }
}
