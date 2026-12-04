// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A write's answer.
 *
 * @param version the version it was written at
 * @param path the written node's path, when the answer names it (an insert: a twin's path carries
 *     the ordinal the server gave it); null otherwise
 */
public record Written(long version, String path) {}
