// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

/** Bytes that are not a valid value of the field's type, or a value that does not fit. */
public class CodecException extends RuntimeException {
    public CodecException(String message) {
        super(message);
    }
}
