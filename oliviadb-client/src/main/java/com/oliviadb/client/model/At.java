// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/**
 * What names one node of type {@code T}: its {@link Address}, or a stored {@link Ref} to it.
 *
 * @param <T> the node's class
 */
public sealed interface At<T> permits Address, Ref {}
