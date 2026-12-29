// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** A keyed child that says neither {@code unique} nor {@code duplicate} is named when the schema is emitted. */
class SchemaTwinsSaidTest {
    @Aggregate
    record Shop(@Key(type = "string(8)") String id) {}

    @Child(parent = Shop.class)
    record Neither(@Key(type = "string(8)") String number) {}

    @Child(parent = Shop.class, unique = true)
    record One(@Key(type = "string(8)") String number) {}

    @Child(parent = Shop.class, duplicate = true)
    record Many(@Key(type = "string(8)") String number) {}

    @Test
    void neitherIsWarnedAndStillEmitsDuplicateAndTheWordSilencesIt() {
        List<String> said = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                said.add(r.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger log = Logger.getLogger(SchemaEmitter.class.getName());
        log.addHandler(handler);
        try {
            String text = SchemaEmitter.emit("twins", 1, Shop.class, Neither.class, One.class, Many.class);
            assertTrue(text.contains("child Neither [number: string(8)] duplicate {"), text);
        } finally {
            log.removeHandler(handler);
        }
        assertEquals(
                List.of("Shop/Neither: says neither unique nor duplicate; 0.7 emits duplicate, 0.8 will emit unique;"
                        + " write the one you mean"),
                said);
    }
}
