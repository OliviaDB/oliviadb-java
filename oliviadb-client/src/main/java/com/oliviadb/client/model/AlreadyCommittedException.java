// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/**
 * The success path after a restart: a result is stored under the application's key, so the transaction was committed
 * earlier, {@code work} was not run now, and {@link #result()} says what was done. It is not a failure.
 */
public class AlreadyCommittedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient TxnResult result;

    AlreadyCommittedException(TxnResult result) {
        super("committed before, at version " + result.version() + ": work was not run");
        this.result = result;
    }

    /** Returns the committed transaction result recorded for the replayed idempotency key. */
    public TxnResult result() {
        return result;
    }
}
