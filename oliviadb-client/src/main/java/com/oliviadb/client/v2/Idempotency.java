// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.util.Locale;

/** Keys of transactions that are sent again safely (OliviaDB/oliviadb#322). */
public final class Idempotency {
    private Idempotency() {}

    /**
     * The key of one operation: the operation it is for (an enum constant, {@code LedgerOp.POST}) and the value
     * that tells one such operation from another. The wire key is {@code post:r1} in every SDK: the constant's name
     * in lower case without underscores, {@code :}, the value.
     *
     * @param scope the kind of operation
     * @param value what tells this one from the others
     * @return the key, for {@link Txn#idempotencyKey}
     */
    public static String key(Enum<?> scope, String value) {
        return scope.name().replace("_", "").toLowerCase(Locale.ROOT) + ":" + value;
    }
}
