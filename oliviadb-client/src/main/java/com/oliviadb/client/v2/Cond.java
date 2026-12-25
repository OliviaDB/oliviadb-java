// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** A generated condition on a node type ({@code AccountCond}): the fields the profile shows, each a {@link Cmp} or null. */
public interface Cond {
    /**
     * The condition object ({@code cond} of a {@link Condition}).
     *
     * @return the object
     */
    ObjectNode toCond();
}
