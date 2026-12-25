// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.util.List;

/**
 * A node type's key without a value: its path and the wire names of its key parts. Generated key records have one
 * ({@code AccountKey.TYPE}); {@code insertAuto} takes it for a type whose last key part the server assigns, and the
 * typed read of the answer takes the key from the answer's path (OliviaDB/oliviadb#565).
 *
 * @param tpath the node type's path ({@code Customer/Account})
 * @param names the wire names of the key parts, in order
 * @param <K> the generated key record; {@code insertAuto} asks it for {@link CanInsert}
 */
public record KeyType<K extends NodeKey>(String tpath, List<String> names) implements NodeKey {
    @Override
    public com.fasterxml.jackson.databind.node.ObjectNode toWire() {
        throw new WireException(tpath + ": a key type has no key value (the server assigns it)");
    }
}
