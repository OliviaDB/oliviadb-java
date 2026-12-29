// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** One queued or sent operation and what to do with its answer. */
final class Op {
    enum Kind {
        INSERT,
        UPDATE,
        DELETE,
        CHECK,
        REQUIRE
    }

    final Kind kind;
    final ObjectNode json;
    final Info info;
    /** Null for an insert whose key the server assigns, until it answers. */
    Address<?> address;

    final Receipt<?> receipt;
    /** The object the answer is put into, or null. */
    Object entity;
    /** {@code update(before, after)}: before, stale afterwards. */
    Object old;

    Class<? extends RuntimeException> raises;
    boolean byField;

    /** The guard of a version the caller gave: a run it refuses is not repeated. */
    boolean given;
    /** A {@code require} of a condition on the result: it is sent after every write. */
    boolean afterWrites;
    /** An unguarded delete or an insert may go by its own route when it is alone. */
    boolean direct;

    Op(Kind kind, ObjectNode json, Info info, Address<?> address) {
        this.kind = kind;
        this.json = json;
        this.info = info;
        this.address = address;
        this.receipt = new Receipt<>(address);
    }
}
