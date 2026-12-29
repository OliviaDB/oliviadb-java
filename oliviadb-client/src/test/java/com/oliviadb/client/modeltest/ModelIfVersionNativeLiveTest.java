// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.model.EntityDb;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;

/** Every test of {@link ModelIfVersionLiveTest} over the native protocol. */
class ModelIfVersionNativeLiveTest extends ModelIfVersionLiveTest {
    private NativePool pool;

    @Override
    EntityDb open() {
        Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
        pool = NativePool.tls(
                List.of(server.nativeHost + ":" + server.nativePort),
                new NativeClient.TlsOptions().caFile(server.ca),
                "token",
                ModelServer.KEY,
                4);
        return EntityDb.open(pool, "ifv", 1, Member.class, Loan.class);
    }

    @AfterAll
    void closePool() {
        if (pool != null) {
            pool.close();
        }
    }
}
