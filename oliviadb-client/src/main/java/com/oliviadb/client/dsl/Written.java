// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * A write's answer.
 *
 * @param version the version it was written at
 * @param path the written node's path, when the answer names it (an insert: a twin's path carries
 *     the ordinal the server gave it); of a write of one operation (a {@code put}) the path of
 *     its result; null for a transaction of several operations (see {@code results})
 * @param results a transaction's answer per operation, in the order the operations were collected
 *     (empty for a single write); not available when {@code resultsOmitted}
 * @param resultsOmitted true when the transaction committed but its answer did not fit a frame of
 *     the native protocol (spec {@code native-protocol.md} 4, "An answer to a write that does not
 *     fit a frame"): the server left the per-operation results out ({@code results_omitted}). The
 *     write is applied: do not send it again; read the data back to see what it did
 * @param replayed for a transaction sent under an idempotency key: true when the server answered with
 *     the result it stored for that key (nothing was written again), false for the first run; null for
 *     a write without a key (OliviaDB/oliviadb#322). It can be true after one call of the application:
 *     the client sends a keyed request again when the first answer did not come, and the result is then
 *     that of this call's own write
 */
public record Written(long version, String path, List<Result> results, boolean resultsOmitted, Boolean replayed) {
    /** Creates a write summary without a replay indicator ({@code replayed = null}). */
    public Written(long version, String path, List<Result> results, boolean resultsOmitted) {
        this(version, path, results, resultsOmitted, null);
    }

    /** Creates a write summary assuming all results are present ({@code resultsOmitted = false}). */
    public Written(long version, String path, List<Result> results) {
        this(version, path, results, false, null);
    }

    /** Creates a single-write summary with {@code version} and {@code path} and no per-op result list. */
    public Written(long version, String path) {
        this(version, path, List.of(), false, null);
    }

    /**
     * The stable identity of the twin this write inserted (a node of a child without a unique key):
     * give it to the path ({@code note(id)}) or to {@link Position#before(Twin)}.
     *
     * @return the identity, or null when the answer names no twin
     */
    public Twin twinId() {
        if (path == null) {
            return null;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        int at = last.lastIndexOf('~');
        return at < 0
                ? null
                : Twin.ord(java.net.URLDecoder.decode(last.substring(at + 1), java.nio.charset.StandardCharsets.UTF_8));
    }

    /** What an operation of a write did, as {@code results[].op} says (spec native-protocol.md 4.11). */
    public enum Op {
        /** A new node was inserted. */
        INSERT,
        /** An existing node was updated. */
        UPDATE,
        /** A node was deleted. */
        DELETE,
        /** A node was moved. */
        MOVE,
        /** A node was copied. */
        COPY,
        /** An unchanged version precondition succeeded. */
        UNCHANGED,
        /** A field check precondition succeeded. */
        CHECK,
        /** A node was read inside the transaction. */
        READ,
        /** An op this client does not know: see {@link Result#op()}. */
        OTHER;

        static Op of(String text) {
            for (Op o : values()) {
                if (o != OTHER && o.name().equalsIgnoreCase(text)) {
                    return o;
                }
            }
            return OTHER;
        }
    }

    /**
     * The answer per operation.
     *
     * @return the results, in the order the operations were collected
     * @throws IllegalStateException when {@link #resultsOmitted()}: the server committed the write
     *     and left the results out, so an empty list (and a {@code get(0)} that fails) would hide
     *     that it was applied
     */
    @Override
    public List<Result> results() {
        if (resultsOmitted) {
            throw new IllegalStateException("the write is committed (version " + version
                    + ") but the server left its per-operation results out of the answer (results_omitted):"
                    + " do not send it again, read the data back");
        }
        return results;
    }

    /**
     * What the server did, for a write of one operation (a {@code put}: {@code insert} or {@code
     * update}).
     *
     * @return the operation's {@code op}
     * @throws IllegalStateException when the write did not have exactly one operation result
     */
    public String op() {
        List<Result> r = results();
        if (r.size() != 1) {
            throw new IllegalStateException("op() is for a write of one operation; this answer has " + r.size());
        }
        return r.get(0).op();
    }

    /**
     * One operation of a transaction as the server answered it ({@code results[]} of {@code POST
     * /v1/txn}).
     *
     * @param op {@code insert}, {@code update}, {@code delete}, {@code read}, {@code unchanged}...
     * @param path the node's path (an inserted twin's path carries the ordinal the server gave it)
     * @param json the whole entry (a read's {@code value}, a delete's {@code deleted})
     */
    public record Result(String op, String path, JsonNode json) {
        /** What the operation did, as a value of {@link Op} ({@link Op#OTHER} for an op this client does not know). */
        public Op operation() {
            return Op.of(op);
        }

        /** The ordinal of a twin's path ({@code ~02} gives {@code 02}), or null for a keyed node. */
        public String ordinal() {
            int i = path == null ? -1 : path.lastIndexOf("/~");
            return i < 0 ? null : path.substring(i + 2);
        }
    }

    /**
     * What a transaction function returned, with the transaction's answer.
     *
     * @param <T> the function's value
     * @param value the value of the last run of the function (it can run again after an unchanged precondition fails)
     * @param written the answer
     */
    public record Done<T>(T value, Written written) {}
}
