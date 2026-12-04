// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * One node found through an index.
 *
 * @param <R> the model of the record's root
 * @param path the indexed node's path
 * @param record its record's path (the root's)
 * @param root the record's root, when the caller's profile shows it (null otherwise)
 */
public record LookupHit<R>(String path, String record, R root) {}
