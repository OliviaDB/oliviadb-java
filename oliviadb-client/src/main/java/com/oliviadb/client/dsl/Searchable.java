// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.Map;

/**
 * An aggregate that may be searched.
 *
 * @param <H> what a hit is (the sealed interface its types' models implement)
 * @param aggregate the aggregate
 * @param hits the hit types' tables by type name
 */
public record Searchable<H>(String aggregate, Map<String, ModelType<? extends H>> hits) {}
