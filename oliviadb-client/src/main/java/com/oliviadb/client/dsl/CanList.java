// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** A listing the profile grants. */
public interface CanList {
    /**
     * The most nodes per call the grant gives, or empty for no limit. A listing without {@code
     * limit(n)} asks for this many (the server's default of 100 would be refused over a smaller
     * grant), and {@code limit(n)} above it throws before anything is sent.
     */
    default java.util.OptionalInt grantLimit() {
        return java.util.OptionalInt.empty();
    }
}
