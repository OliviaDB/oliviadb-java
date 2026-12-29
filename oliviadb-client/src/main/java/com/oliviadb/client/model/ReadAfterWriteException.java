// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** A read in a transaction after its first queued write. */
public class ReadAfterWriteException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    ReadAfterWriteException(String message) {
        super(message);
    }
}
