// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#275: a {@code put} (one operation of {@code POST /v1/txn}) names the written
 * node. The answer's shape is network-api.md, {@code TxnResult}: {@code results[].path}.
 */
class WrittenPathTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void aWriteOfOneOperationHasThePathOfItsResult() throws Exception {
        var w = Db.written(JSON.readTree("{\"version\":5,\"results\":[{\"op\":\"insert\",\"path\":\"Note/N1\"}]}"));
        assertEquals("Note/N1", w.path());
        assertEquals("insert", w.op());
    }

    @Test
    void aTransactionOfSeveralOperationsHasNoSinglePath() throws Exception {
        var w = Db.written(
                JSON.readTree(
                        "{\"version\":5,\"results\":[{\"op\":\"insert\",\"path\":\"Note/N1\"},{\"op\":\"update\",\"path\":\"Note/N2\"}]}"));
        assertNull(w.path());
    }
}
