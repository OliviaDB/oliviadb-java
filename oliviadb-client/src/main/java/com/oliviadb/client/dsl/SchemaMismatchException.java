// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A node written with a layout that conflicts with the generated code's: another type under the same
 * field number, or a layout the connection cannot describe.
 */
public class SchemaMismatchException extends RuntimeException {
    private final String nodePath;

    public SchemaMismatchException(String message) {
        this(message, null);
    }

    private SchemaMismatchException(String message, String nodePath) {
        super(message);
        this.nodePath = nodePath;
    }

    /** The path of the node that could not be read (for example {@code Customer/C1/Account/A2}), or null when not known. */
    public String nodePath() {
        return nodePath;
    }

    /** The same mismatch, naming the node it was found in. */
    SchemaMismatchException at(String nodePath) {
        return new SchemaMismatchException(nodePath + ": " + getMessage(), nodePath);
    }
}
