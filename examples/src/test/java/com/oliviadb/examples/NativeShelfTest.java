// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.NativeClient;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NativeShelfTest {
    @Test
    void writeAndReadAShelf() {
        String address = System.getenv("OLIVIADB_NATIVE_ADDR");
        if (!"1".equals(System.getenv("OLIVIADB_REQUIRE_SERVER"))) {
            assumeTrue(address != null, "set OLIVIADB_NATIVE_ADDR to run the example");
        }
        String[] parts = address.split(":", 2);
        String host = parts[0];
        int port = Integer.parseInt(parts[1]);
        String key = System.getenv("OLIVIADB_API_KEY");
        boolean tls = "1".equals(System.getenv("OLIVIADB_NATIVE_TLS"));
        var options = new NativeClient.TlsOptions();
        String ca = System.getenv("OLIVIADB_CA_FILE");
        if (ca != null) {
            options.caFile(Path.of(ca));
        }
        try (NativeClient db = tls
                ? NativeClient.connectTls(host, port, options, "token", key)
                : NativeClient.connectTcp(host, port, "token", key)) {
            var json = new ObjectMapper();
            String path = "Shelf/ex" + ProcessHandle.current().pid();
            var fields = json.createObjectNode();
            fields.putObject("fields").put("label", "Workshop").put("count", 2);
            assertEquals(201, db.write("POST", path, fields).status);
            try {
                var shelf = db.get(path, Map.of()).toJson(false);
                assertEquals("Workshop", shelf.path("fields").path("label").asText());
                assertEquals(2, shelf.path("fields").path("count").asInt());
            } finally {
                db.write("DELETE", path, json.createObjectNode());
            }
        }
    }
}
