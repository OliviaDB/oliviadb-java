// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbException;
import java.util.Optional;

/**
 * The write was sent and its outcome is not known. {@link #key()} is the idempotency key to ask {@code txnResult}
 * with; empty when the profile keeps no results.
 */
public class OutcomeUnknownException extends OliviaDbException.OutcomeUnknownException {
    private static final long serialVersionUID = 1L;
    private final String key;

    OutcomeUnknownException(int status, JsonNode problem, Throwable cause, String key) {
        super(status, problem, cause);
        this.key = key;
    }

    /** Returns the application idempotency key associated with the ambiguous transaction, if set. */
    public Optional<String> key() {
        return Optional.ofNullable(key);
    }
}
