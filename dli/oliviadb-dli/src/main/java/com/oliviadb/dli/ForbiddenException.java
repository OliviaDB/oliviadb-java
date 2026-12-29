// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.Optional;

/** A DL/I server refused with 403: the key or token may not do this. */
public final class ForbiddenException extends LibraryException {
    private final String scope;

    ForbiddenException(String message, String scope) {
        super(message, 403);
        this.scope = scope;
    }

    /** The scope the server says is missing ({@code oliviadb.read}, {@code oliviadb.write}), when it says one. */
    public Optional<String> scope() {
        return Optional.ofNullable(scope);
    }
}
