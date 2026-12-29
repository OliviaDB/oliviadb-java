// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A hook around each request of a typed {@link Db} (OliviaDB/oliviadb#111): it is told when the
 * request starts, can make a span or an observation current on the calling thread while the
 * request is sent (so that a trace context source such as {@code OtelTraceparent} sees it), and is
 * told how the request ended. {@link RequestObserver} is the simpler form that only hears of the
 * end. Add one with {@link Db#instrument}.
 */
public interface RequestInstrumentation {
    /**
     * A request is about to be sent.
     *
     * @param operation {@code read}, {@code write}, {@code txn}, {@code lookup}, {@code search} or
     *     {@code changes}
     * @return what ends it; never null
     */
    Started start(String operation);

    /** One request in flight. */
    interface Started {
        /**
         * Makes this request current on the calling thread until the scope is closed; the client
         * opens it around sending the request and closes it before it returns (an asynchronous
         * request completes on another thread, where no scope is open).
         */
        default Scope makeCurrent() {
            return Scope.NONE;
        }

        /**
         * The request ended.
         *
         * @param outcome {@code ok}, the HTTP status of a refusal, or {@code error}
         * @param error the failure; null when it succeeded
         */
        void end(String outcome, Throwable error);
    }

    /** A current scope; closing it makes the previous one current again. */
    @FunctionalInterface
    interface Scope extends AutoCloseable {
        /** No-op scope whose {@link #close()} performs nothing. */
        Scope NONE = () -> {};

        @Override
        void close();
    }
}
