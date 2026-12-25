// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** A generated draft or patch: the {@code fields} object of an insert or an update. */
public interface Fields {
    /**
     * The {@code fields} object.
     *
     * @return the fields to write
     */
    ObjectNode toFields();

    /**
     * The {@code add} object of an update: the amounts to add to numeric fields (a generated patch of a type with
     * numeric fields has it; the others add nothing).
     *
     * @return the amounts, empty when none
     */
    default ObjectNode toAdd() {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
    }
}
