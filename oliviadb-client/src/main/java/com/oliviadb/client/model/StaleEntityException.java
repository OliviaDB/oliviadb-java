// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** {@code save}, {@code update} or {@code delete} of an object whose values are not the server's, or that this {@code EntityDb} never read or inserted. */
public class StaleEntityException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    StaleEntityException(String message) {
        super(message);
    }
}
