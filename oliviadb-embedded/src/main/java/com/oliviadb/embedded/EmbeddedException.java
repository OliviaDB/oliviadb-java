// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

/**
 * A failure of the embedded library itself: it was not found, has another C ABI version, refused the
 * schema, or the store is closed. A refusal of a request is not this: it is an {@link
 * com.oliviadb.client.OliviaDbException} with the status and problem document, as over HTTP.
 */
public class EmbeddedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates an embedded-library exception with the given diagnostic message. */
    public EmbeddedException(String message) {
        super(message);
    }
}
