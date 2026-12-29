// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.time.Duration;

/**
 * One connect attempt of a {@link NativePool} (OliviaDB/oliviadb#111, #158): the first connect of a
 * slot, one after the connection ended, or one that failed.
 *
 * @param slot the pool slot, from 0
 * @param attempt the consecutive failed connects before this one plus one
 * @param delay what the pool waited before this attempt ({@link Duration#ZERO} for the first after a
 *     success)
 * @param failure why it did not connect ({@code null} when it connected)
 */
public record ReconnectEvent(int slot, int attempt, Duration delay, RuntimeException failure) {
    /** Returns {@code true} when this connection attempt succeeded ({@code failure == null}). */
    public boolean connected() {
        return failure == null;
    }
}
