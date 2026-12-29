// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.v2.Version;
import java.util.HashMap;
import java.util.Map;

/** What the SDK knows about one object: never a field of it. */
final class State {
    final EntityDb db;
    Address<?> address;
    Version version;
    /** The case of the node, of a type with cases. */
    String member;
    /** The canonical wire values at the load, of the fields the read gave. */
    Map<String, JsonNode> loaded = new HashMap<>();
    /** The values are not the server's. */
    boolean stale;
    /** A transaction's commit depends on the node already. */
    boolean guarded;
    /** The attempt that read it, until that attempt committed. */
    Tx txn;

    State(EntityDb db, Address<?> address, Version version, Tx txn) {
        this.db = db;
        this.address = address;
        this.version = version;
        this.txn = txn;
    }
}
