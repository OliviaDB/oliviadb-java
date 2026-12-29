// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/** A page cursor that is not one, or is of another listing: an invalid request. A web service answers 400. */
public final class InvalidCursorException extends WireException {
    private static final long serialVersionUID = 1L;

    InvalidCursorException(String message) {
        super(message);
    }
}
