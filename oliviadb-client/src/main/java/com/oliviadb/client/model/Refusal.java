// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.oliviadb.client.OliviaDbException;

/**
 * What the application's declared exception is built from: give it a constructor {@code (Refusal)}.
 *
 * @param kind which declaration named the exception
 * @param address the node the refused operation is about
 * @param index the unique index, for {@link Kind#UNIQUE_INDEX}
 * @param condition the declared condition, for {@link Kind#CONDITION}
 * @param cause the server's refusal
 */
public record Refusal(Kind kind, Address<?> address, String index, String condition, OliviaDbException cause) {
    /** Category of server refusal that triggered a mapped application exception. */
    public enum Kind {
        /** Target node was not found (HTTP 404). */
        NOT_FOUND,
        /** Insert collided with an existing node key (HTTP 409). */
        ALREADY_EXISTS,
        /** Write violated a unique secondary index (HTTP 409). */
        UNIQUE_INDEX,
        /** Declared schema condition failed (HTTP 412). */
        CONDITION,
        /** Explicit {@code Tx.check} precondition failed (HTTP 412). */
        CHECK
    }
}
