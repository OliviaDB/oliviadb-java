// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** A raw path that a URL would carry differently from how it is written is not sent. */
class RawPathTest {
    @Test
    void whatWouldReachAnotherNodeIsRefused() {
        try (OliviaDbClient c = OliviaDbClient.builder(URI.create("http://127.0.0.1:1"))
                .token("t")
                .retries(0)
                .retryFor(Duration.ZERO)
                .build()) {
            for (String p : new String[] {"C/A#1", "C/A?x=1#y", "C/A\\B", "C/A\t1", "C/A "}) {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> c.request("GET", "/v1/aggregates/Customer/" + p, null),
                        p);
            }
            // Encoded, such a key is carried: this one fails only for want of a server.
            assertThrows(OliviaDbException.class, () -> c.request("GET", "/v1/aggregates/Customer/A%231", null));
        }
    }
}
