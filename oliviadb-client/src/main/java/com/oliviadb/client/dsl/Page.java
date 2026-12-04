// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.List;

/**
 * One page of a listing.
 *
 * @param <T> the model
 * @param nodes the nodes
 * @param next give it to {@code afterNext} for the next page; null after the last
 * @param version the version read
 */
public record Page<T>(List<T> nodes, String next, long version) {}
