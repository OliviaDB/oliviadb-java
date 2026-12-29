// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelServerTest {
    @Test
    void aPortTakenBeforeTheServerBindsIsNotTheEnd(@TempDir Path dir) throws Exception {
        String binary = System.getenv("OLIVIADB_SERVER_BIN");
        Assumptions.assumeTrue(binary != null, "OLIVIADB_SERVER_BIN is not set: no server to start");
        try (var taken = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            boolean[] given = {false};
            ModelServer.Ports ports = () -> {
                if (!given[0]) {
                    given[0] = true;
                    return taken.getLocalPort();
                }
                try (var free = new ServerSocket(0)) {
                    return free.getLocalPort();
                }
            };
            try (var server = ModelServer.start(binary, dir, Bank.schema(), "", ports)) {
                assertTrue(!server.url.endsWith(":" + taken.getLocalPort()), server.url);
            }
        }
    }
}
