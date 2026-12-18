// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.util.Optional;

/**
 * What a write result holds when a value may not be available. It is not an error: an omitted or
 * unreported value does not undo the commit it belongs to.
 *
 * @param <T> the value
 */
public sealed interface Reported<T> {
    /** The server reported it and it decoded. */
    record Value<T>(T value) implements Reported<T> {}

    /** The answer carried no per-operation results ({@code results_omitted}): the commit is applied. */
    record Omitted<T>() implements Reported<T> {}

    /** The server reported it and the SDK could not decode it. */
    record Undecodable<T>(String reason) implements Reported<T> {}

    /** The protocol does not report it for this operation. */
    record Unreported<T>() implements Reported<T> {}

    /** The value, or empty for the three cases that hold none. */
    default Optional<T> asValue() {
        return this instanceof Value<T> v ? Optional.of(v.value()) : Optional.empty();
    }
}
