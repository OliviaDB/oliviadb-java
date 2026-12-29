// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.OliviaDbException;

/**
 * A node written with a layout that conflicts with the generated code's: another type under the same
 * field number, or a layout the connection cannot describe.
 */
public class SchemaMismatchException extends OliviaDbException {
    private final String text;
    private final String nodePath;

    /** Creates a schema-mismatch exception with diagnostic {@code message} and no node path. */
    public SchemaMismatchException(String message) {
        this(message, null);
    }

    private SchemaMismatchException(String message, String nodePath) {
        super(
                0,
                JsonNodeFactory.instance
                        .objectNode()
                        .put("type", "schema-mismatch")
                        .put("detail", message)
                        .put("retryable", false));
        this.text = message;
        this.nodePath = nodePath;
    }

    @Override
    public String getMessage() {
        return text;
    }

    /** The path of the node that could not be read (for example {@code Customer/C1/Account/A2}), or null when not known. */
    public String nodePath() {
        return nodePath;
    }

    /** The same mismatch, naming the node it was found in. */
    SchemaMismatchException at(String nodePath) {
        return new SchemaMismatchException(nodePath + ": " + text, nodePath);
    }
}
