// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/**
 * What the client writes to its log and into its errors: no record key and no looked up value, and
 * one warning when the key goes unencrypted to another host (OliviaDB/oliviadb#1096).
 */
class WarningsTest {
    @Test
    void aFailedRequestsErrorNamesTheRouteWithoutKeys() {
        try (OliviaDbClient c = OliviaDbClient.builder(URI.create("http://127.0.0.1:1"))
                .token("t")
                .retries(0)
                .retryFor(Duration.ZERO)
                .build()) {
            OliviaDbException e = assertThrows(
                    OliviaDbException.class, () -> c.request("GET", "/v1/Customer/secret-key/Account/A1", null));
            assertFalse(e.getMessage().contains("secret-key"), e.getMessage());
        }
    }

    @Test
    void clearTextToAnotherHostIsSaidOnce() {
        List<String> said = new ArrayList<>();
        Logger log = Logger.getLogger("com.oliviadb.client");
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                said.add(r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        log.addHandler(h);
        try {
            for (String url : List.of(
                    "http://127.0.0.1:8080",
                    "http://localhost:8080",
                    "http://[::1]:8080",
                    "https://db.example.invalid")) {
                OliviaDbClient.builder(URI.create(url)).token("t").build().close();
            }
            assertEquals(List.of(), said);
            for (int i = 0; i < 2; i++) {
                OliviaDbClient.builder(URI.create("http://db.example.invalid:8080"))
                        .token("t")
                        .build()
                        .close();
            }
        } finally {
            log.removeHandler(h);
        }
        assertEquals(1, said.size(), said.toString());
        assertTrue(said.get(0).contains("not encrypted"));
    }
}
