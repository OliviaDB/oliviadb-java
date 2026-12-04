// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** An answer the generated code cannot read as its model (a field missing or of another type). */
public class DecodeException extends RuntimeException {
    public DecodeException(String message) {
        super(message);
    }
}
