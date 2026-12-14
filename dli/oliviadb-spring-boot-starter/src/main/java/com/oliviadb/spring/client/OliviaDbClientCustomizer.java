// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;

/**
 * Adjusts the clients the starter makes before they are built (OliviaDB/oliviadb#111): add retry
 * and reconnect hooks, a traceparent source. Every customizer bean is applied, in order, to the
 * HTTP client's builder and to the native pool.
 */
public interface OliviaDbClientCustomizer {
    /** The builder of the HTTP client, before {@code build()}. */
    default void customize(OliviaDbClient.Builder builder) {}

    /** The native pool, before its first connect. */
    default void customize(NativePool pool) {}
}
