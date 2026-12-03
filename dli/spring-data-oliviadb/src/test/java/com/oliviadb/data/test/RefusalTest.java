// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.bad.BadApp;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** A query method with no cheap plan stops the application from starting, naming the method. */
class RefusalTest {
    @Test
    void planlessQueryIsRefusedAtStartup() throws Exception {
        Path dir = Files.createTempDirectory("oliviadb-refusal");
        Exception e = assertThrows(
                Exception.class,
                () -> new SpringApplicationBuilder(BadApp.class)
                        .properties("oliviadb.data-dir=" + dir, "oliviadb.sync=false")
                        .run()
                        .close());
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            all.append(t.getMessage()).append('\n');
        }
        assertTrue(all.toString().contains("BadCustomers.findByCity: no cheap plan"), all.toString());
        assertTrue(all.toString().contains("@Scan"), all.toString());
    }
}
