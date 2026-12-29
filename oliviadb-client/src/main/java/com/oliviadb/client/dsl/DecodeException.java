// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.OliviaDbException;

/**
 * An answer the generated code cannot read as its model (a field missing or of another type). A
 * client-side {@link OliviaDbException} (status 0, never retryable), so one {@code catch} covers every
 * error the SDK throws, as in the other languages (OliviaDB/oliviadb#262).
 */
public class DecodeException extends OliviaDbException {
    private final String text;

    /** Creates a decode exception with diagnostic {@code message}. */
    public DecodeException(String message) {
        super(
                0,
                JsonNodeFactory.instance
                        .objectNode()
                        .put("type", "decode")
                        .put("detail", message)
                        .put("retryable", false));
        this.text = message;
    }

    @Override
    public String getMessage() {
        return text;
    }
}
