// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.OliviaDbException;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A tenant of an {@link Embedded} store as one principal. It answers the network API's native routes
 * as the server does (status, body, version), so {@code new Db(client)} runs the typed code
 * unchanged. A refusal is the {@link OliviaDbException} the HTTP client throws.
 */
public final class EmbeddedClient implements JsonTransport {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Embedded store;
    private final String tenant;
    private final String principal;

    EmbeddedClient(Embedded store, String tenant, String principal) {
        this.store = store;
        this.tenant = tenant;
        this.principal = principal;
    }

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
        String out = Native.request(store.handle(), tenant, principal, method, path, text, status);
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
            throw new OliviaDbException(a.status(), v);
        }
        return v;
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
