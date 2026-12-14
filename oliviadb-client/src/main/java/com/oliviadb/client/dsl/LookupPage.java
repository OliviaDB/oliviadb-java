// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.List;

/**
 * One page of an index range.
 *
 * @param <R> the model of the root
 * @param hits the hits
 * @param next give it to {@code afterNext} for the next page; null after the last
 * @param version the version read
 */
public record LookupPage<R>(List<LookupHit<R>> hits, String next, long version) {}
