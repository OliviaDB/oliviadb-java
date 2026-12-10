// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/**
 * What the typed client ({@link com.oliviadb.client.dsl.Db}) needs of a native connection: the
 * requests of the native protocol. {@link NativeClient} is one connection; {@link NativePool}
 * spreads requests over several connections, opens a new one when one has ended and follows the
 * nodes in order. The typed client takes this interface, so the application does not rebuild it
 * after a restart.
 */
public interface NativeTransport extends AutoCloseable {
    /** A node, tree or listing ({@code GET}). */
    NativeClient.Rows get(String path, Map<String, String> params);

    /** A lookup in an index. */
    NativeClient.Rows lookup(String index, Map<String, String> params);

    /** A search of an aggregate. */
    NativeClient.Rows search(String aggregate, JsonNode body);

    /** A write ({@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}). */
    NativeClient.Ack write(String method, String path, JsonNode body);

    /** A transaction. */
    NativeClient.Ack txn(JsonNode body);

    /** The fields of a writer layout a descriptor of this transport described, or null. */
    List<String[]> layoutFields(String layout);

    /** The change stream's records as they come, until the returned stream is closed. */
    NativeClient.Changes changes(List<String> paths, String from);

    /** Whether no request can succeed any more (a pool: it is closed). */
    boolean isClosed();

    @Override
    void close();
}
