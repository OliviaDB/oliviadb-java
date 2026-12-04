// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A model and the version it was read at.
 *
 * @param <M> the model
 * @param model the model
 * @param version the version
 */
public record Versioned<M>(M model, long version) {}
