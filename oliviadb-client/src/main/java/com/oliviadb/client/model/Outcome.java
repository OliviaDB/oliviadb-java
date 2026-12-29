// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** What happened to a node ({@code sdk-dsl.md} 3.10). Open: a newer server's value keeps its text. */
public sealed interface Outcome {
    /** The values this client knows. */
    enum Named implements Outcome {
        /** A new node was inserted. */
        INSERTED,
        /** An existing node was updated or replaced. */
        UPDATED,
        /** A node (and its subtree) was deleted. */
        DELETED,
        /** A precondition check or unchanged assertion succeeded. */
        CHECKED,
        /** A node was read inside the transaction. */
        READ,
        /** A node was moved to a new path. */
        MOVED,
        /** A node was copied to a new path. */
        COPIED
    }

    /** A value this client does not know. */
    record Other(String text) implements Outcome {}

    /** Constant for {@link Named#INSERTED}. */
    Outcome INSERTED = Named.INSERTED;
    /** Constant for {@link Named#UPDATED}. */
    Outcome UPDATED = Named.UPDATED;
    /** Constant for {@link Named#DELETED}. */
    Outcome DELETED = Named.DELETED;
    /** Constant for {@link Named#CHECKED}. */
    Outcome CHECKED = Named.CHECKED;
    /** Constant for {@link Named#READ}. */
    Outcome READ = Named.READ;
    /** Constant for {@link Named#MOVED}. */
    Outcome MOVED = Named.MOVED;
    /** Constant for {@link Named#COPIED}. */
    Outcome COPIED = Named.COPIED;

    /** The outcome of a result's {@code op}. */
    static Outcome of(String op) {
        return switch (op) {
            case "insert" -> INSERTED;
            case "update", "replace" -> UPDATED;
            case "delete" -> DELETED;
            case "check", "unchanged" -> CHECKED;
            case "read" -> READ;
            case "move" -> MOVED;
            case "copy" -> COPIED;
            default -> new Other(op);
        };
    }
}
