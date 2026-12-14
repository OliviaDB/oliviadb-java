// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.time.Duration;

/**
 * A request that was not done and is sent again (OliviaDB/oliviadb#111), told to the hooks of
 * {@link OliviaDbClient.Builder#onRetry} before the client waits. A write that was sent and got no
 * answer is not sent again and is no event: it ends the call with {@link OliviaDbException#outcomeUnknown()}.
 *
 * @param method the HTTP method
 * @param path the request path; it names the record's key, use {@link #pathTemplate()} for a label
 * @param attempt the attempt that failed, from 1
 * @param error why it is sent again: an {@link OliviaDbException} the server marked retryable, or the
 *     {@link java.io.IOException} of a node that could not be reached
 * @param delay how long the client waits first (zero: another node is tried at once)
 */
public record RetryEvent(String method, String path, int attempt, Throwable error, Duration delay) {
    /** The path without its keys, see {@link #pathTemplate(String)}. */
    public String pathTemplate() {
        return pathTemplate(path);
    }

    /**
     * A request path without its keys: in an aggregate path ({@code /v1/aggregates/Customer/C1/Account/A2},
     * or a native request's {@code /Customer/C1}) the type names stay and each key becomes {@code {key}};
     * of any other route the first two segments stay and the rest is {@code {...}}. The query string is
     * dropped. The form a span name or a metric label may carry, since a key can be personal data.
     */
    public static String pathTemplate(String path) {
        String base = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
        java.util.List<String> parts = java.util.Arrays.stream(base.split("/"))
                .filter(x -> !x.isEmpty())
                .toList();
        java.util.List<String> out = new java.util.ArrayList<>();
        java.util.List<String> rest = parts;
        if (parts.size() >= 2 && parts.get(0).equals("v1") && parts.get(1).equals("aggregates")) {
            out.add("v1");
            out.add("aggregates");
            rest = parts.subList(2, parts.size());
        } else if (!parts.isEmpty() && parts.get(0).equals("v1")) {
            int keep = parts.size() > 2 && parts.get(1).equals("lookup") ? 3 : Math.min(2, parts.size());
            out.addAll(parts.subList(0, keep));
            if (parts.size() > keep) {
                out.add("{...}");
            }
            return "/" + String.join("/", out);
        } else if (!parts.isEmpty() && FIXED_ROUTES.contains(parts.get(0))) {
            return "/" + parts.get(0) + (parts.size() > 1 ? "/{...}" : "");
        }
        for (int i = 0; i < rest.size(); i++) {
            out.add(i % 2 == 0 ? rest.get(i) : "{key}");
        }
        return "/" + String.join("/", out);
    }

    private static final java.util.Set<String> FIXED_ROUTES = java.util.Set.of(
            "memory", "state", "txn", "layouts", "lookup", "search", "changes", "watch", "admin", "data");
}
