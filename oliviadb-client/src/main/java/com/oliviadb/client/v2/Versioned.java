// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A node and the version it was read at; {@code Guards.ifVersion} takes it.
 *
 * @param <T> the read type
 * @param model the node
 * @param version the version
 */
public record Versioned<T>(T model, Version version) {}
