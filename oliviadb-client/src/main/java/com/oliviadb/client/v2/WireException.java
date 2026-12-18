// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/** A value did not decode, or may not be encoded; the text names the field and why. */
public final class WireException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public WireException(String message) {
        super(message);
    }
}
