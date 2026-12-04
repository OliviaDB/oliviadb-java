// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A node written with a layout that conflicts with the generated code's: another type under the same
 * field number, or a layout the connection cannot describe.
 */
public class SchemaMismatchException extends RuntimeException {
    public SchemaMismatchException(String message) {
        super(message);
    }
}
