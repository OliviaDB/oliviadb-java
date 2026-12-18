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
 */
public record Written(long version, String path, List<Result> results, boolean resultsOmitted) {
    public Written(long version, String path, List<Result> results) {
        this(version, path, results, false);
    }

    public Written(long version, String path) {
        this(version, path, List.of(), false);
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
