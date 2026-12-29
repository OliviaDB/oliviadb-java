// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.internal;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.OliviaDbException;

/** Refusals the client makes itself, before anything is sent. */
public final class Refusals {
    private Refusals() {}

    /** A key part with no text: {@code Product/} is the listing of all products. */
    public static OliviaDbException emptyKey(String of) {
        return OliviaDbException.of(
                400,
                JsonNodeFactory.instance
                        .objectNode()
                        .put("type", "invalid-request")
                        .put("detail", of + ": a key part is not empty"));
    }
}
