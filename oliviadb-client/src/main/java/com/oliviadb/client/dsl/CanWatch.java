// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.Map;

/**
 * A path whose changes the profile lets watch (generated per {@code watch} grant).
 *
 * @param <C> what a change's node is (the sealed interface the watched type's and the types
 *     under it's models implement)
 */
public interface CanWatch<C> {
    Path path();

    /** The types a change may be of, by type name. */
    Map<String, ModelType<? extends C>> watchTypes();
}
