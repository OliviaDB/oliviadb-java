// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A ranked search result.
 *
 * @param <H> what a hit is
 * @param hit the node's model
 * @param path its path
 * @param score its score
 */
public record Scored<H>(H hit, String path, double score) {}
