// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** A second {@code save} or {@code update} of one node in one run of a transaction. */
public class DuplicateWriteException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    DuplicateWriteException(String message) {
        super(message);
    }
}
