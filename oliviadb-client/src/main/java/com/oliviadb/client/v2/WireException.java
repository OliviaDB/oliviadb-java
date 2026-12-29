// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/** A value did not decode, or may not be encoded; the text names the field and why. */
public class WireException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates a wire codec exception naming the offending field and reason. */
    public WireException(String message) {
        super(message);
    }
}
