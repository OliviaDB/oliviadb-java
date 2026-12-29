// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbException;

/** A node changed under a guard of {@code save}, {@code update}, {@code delete} or of a read. */
public class ConcurrentUpdateException extends OliviaDbException.StaleRecordException {
    private static final long serialVersionUID = 1L;

    /** A dependency a transaction added from what it read: the work may run again. */
    final transient boolean rerun;

    ConcurrentUpdateException(int status, JsonNode problem, boolean rerun) {
        super(status, problem);
        this.rerun = rerun;
    }
}
