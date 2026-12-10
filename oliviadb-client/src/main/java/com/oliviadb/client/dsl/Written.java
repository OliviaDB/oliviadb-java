// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * A write's answer.
 *
 * @param version the version it was written at
 * @param path the written node's path, when the answer names it (an insert: a twin's path carries
 *     the ordinal the server gave it); null otherwise (a transaction: see {@code results})
 * @param results a transaction's answer per operation, in the order the operations were collected
 *     (empty for a single write)
 */
public record Written(long version, String path, List<Result> results) {
    public Written(long version, String path) {
        this(version, path, List.of());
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
     * @param value the value of the last run of the function (it runs again after a 412)
     * @param written the answer
     */
    public record Done<T>(T value, Written written) {}
}
