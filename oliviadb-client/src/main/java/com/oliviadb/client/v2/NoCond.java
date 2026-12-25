// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** The condition type of a listing without {@code where}: there is no value of it. */
public final class NoCond implements Cond {
    private NoCond() {}

    @Override
    public ObjectNode toCond() {
        throw new WireException("this listing has no condition");
    }
}
