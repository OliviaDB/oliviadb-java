// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Transaction handles (spec {@code native-protocol.md} 4.15, capability {@code txn.id}): one string a
 * write can be asked about, {@code base64url(0x01 | 16 random bytes | route)} without padding. The
 * clients give each write without an idempotency key a fresh one when the server has the capability.
 */
public final class TxnId {
    static final String CAPABILITY = "txn.id";
    static final String HEADER = "OliviaDB-Txn-Id";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TxnId() {}

    /**
     * A fresh handle, to store before the write is sent.
     *
     * @param paths the paths the write is about, in the order of its operations; the first one with a
     *     literal type and key is the handle's route
     * @return the handle
     */
    public static String create(String... paths) {
        byte[] route = route(List.of(paths)).getBytes(StandardCharsets.UTF_8);
        byte[] raw = new byte[17 + route.length];
        byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        raw[0] = 1;
        System.arraycopy(random, 0, raw, 1, 16);
        System.arraycopy(route, 0, raw, 17, route.length);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /**
     * {@code /TYPE/KEY} of the first path whose first two segments are written literally (not empty,
     * no {@code +}, {@code $} or {@code *}) and give at most 2048 bytes; empty when there is none.
     *
     * @param paths the paths, in the order of the operations
     * @return the route
     */
    public static String route(List<String> paths) {
        for (String p : paths) {
            String[] parts = (p.startsWith("/") ? p.substring(1) : p).split("/", -1);
            if (parts.length >= 2 && literal(parts[0]) && literal(parts[1])) {
                String route = "/" + parts[0] + "/" + parts[1];
                if (route.getBytes(StandardCharsets.UTF_8).length <= 2048) {
                    return route;
                }
            }
        }
        return "";
    }

    private static boolean literal(String s) {
        return !s.isEmpty() && s.indexOf('+') < 0 && s.indexOf('$') < 0 && s.indexOf('*') < 0;
    }

    /** A fresh handle for the operations of a {@code /v1/txn} body. */
    static String forBody(JsonNode body) {
        List<String> paths = new ArrayList<>();
        body.path("ops").forEach(op -> paths.add(op.path("path").asText("")));
        return create(paths.toArray(String[]::new));
    }

    /** Whether a {@code /v1/txn} body takes a handle of the client's: no key, no lookup, none yet. */
    static boolean wants(JsonNode body) {
        return body instanceof ObjectNode && !body.has("txn_id") && !body.has("idempotency_key") && !body.has("lookup");
    }

    static OliviaDbException.NotSupportedException none() {
        ObjectNode p = OliviaDbClient.JSON.createObjectNode();
        p.put("type", "not-supported").put("detail", "the server has no transaction handles (capability txn.id)");
        return new OliviaDbException.NotSupportedException(422, p);
    }

    /** An unknown outcome of the write carries its handle. */
    static Throwable carry(Throwable failure, String handle) {
        if (handle != null
                && failure instanceof OliviaDbException.OutcomeUnknownException u
                && u.problem() instanceof ObjectNode p
                && !p.has("txn_id")) {
            p.put("txn_id", handle);
        }
        return failure;
    }
}
