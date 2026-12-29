// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.Objects;

/**
 * The options of {@code runTxn}: {@code TxnOptions.key("order-7").maxAttempts(2)}.
 *
 * {@snippet :
 * import com.oliviadb.client.model.TxnOptions;
 * TxnOptions opts = TxnOptions.key("order-7").maxAttempts(2);
 * System.out.println(opts);
 * }
 */
public final class TxnOptions {
    final String key;
    final int attempts;

    private TxnOptions(String key, int attempts) {
        this.key = key;
        this.attempts = attempts;
    }

    /** The application's durable idempotency key: recovery across a restart. */
    public static TxnOptions key(String key) {
        return new TxnOptions(Objects.requireNonNull(key), 4);
    }

    /** At most this many runs of the work (one and three more by default). */
    public TxnOptions maxAttempts(int attempts) {
        if (attempts < 1) {
            throw new IllegalArgumentException("maxAttempts is at least 1");
        }
        return new TxnOptions(key, attempts);
    }
}
