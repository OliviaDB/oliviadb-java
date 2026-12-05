// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The client tests run only with the test server's variables; a run that requires it
 * (OLIVIADB_REQUIRE_SERVER=1, as check.sh sets) fails here instead of skipping them.
 */
class ServerRequiredTest {
    @Test
    void theServerIsGivenWhenRequired() {
        if ("1".equals(System.getenv("OLIVIADB_REQUIRE_SERVER"))) {
            assertTrue(
                    System.getenv("OLIVIADB_SERVER_URL") != null && System.getenv("OLIVIADB_NATIVE_ADDR") != null,
                    "OLIVIADB_REQUIRE_SERVER=1 but the test server is not set");
        }
    }
}
