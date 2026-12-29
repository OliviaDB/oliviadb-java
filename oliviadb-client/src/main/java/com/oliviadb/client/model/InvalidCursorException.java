// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** A page cursor that is not one of a listing: an invalid request. A web service answers 400. */
public final class InvalidCursorException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    InvalidCursorException(String message) {
        super(message);
    }
}
