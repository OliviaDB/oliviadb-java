// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A label with a line break or a tab is written with the schema language's escapes: the emitted
 * text is one the command line reads.
 */
class SchemaEscapesTest {
    @Aggregate
    record Thing(
            @Key(type = "string(4)") String id,

            @com.oliviadb.client.schema.Field(number = 1, type = "string(8)", label = "two\nlines\tand \"quotes\" \\")
            String name) {}

    @Test
    void lineBreaksAndTabsAreEscaped() {
        String text = SchemaEmitter.emit("esc", 1, Thing.class);
        assertTrue(text.contains("\"two\\nlines\\tand \\\"quotes\\\" \\\\\""), text);
    }
}
