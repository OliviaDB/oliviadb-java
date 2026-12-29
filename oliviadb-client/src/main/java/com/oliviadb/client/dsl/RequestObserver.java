// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * Told of every request a {@link Db} makes ({@link Db#observe}), after it ends: for metrics and
 * tracing. Called on the requesting thread; it must not throw and should return quickly.
 */
@FunctionalInterface
public interface RequestObserver {
    /**
     * Records one completed typed client request.
     *
     * @param operation {@code read}, {@code write}, {@code txn}, {@code lookup}, {@code search} or
     *     {@code changes}
     * @param outcome {@code ok}, or the HTTP status of a refusal ({@code 412}, {@code 404}, ...),
     *     or {@code error} when the request failed without one (a lost connection)
     * @param nanos how long the request took
     */
    void request(String operation, String outcome, long nanos);
}
