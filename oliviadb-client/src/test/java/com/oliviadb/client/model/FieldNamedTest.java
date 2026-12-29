// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * A {@code timestamp} holds microseconds (spec {@code schema.md}); the refusal of a finer {@code Instant} names the field
 * (OliviaDB/oliviadb#363).
 */
class FieldNamedTest {
    @Aggregate
    record Posted(
            @Key(type = "string(8)") String id,
            @Field(number = 1) Instant at) {}

    @Test
    void theFieldIsNamed() {
        var info = new Info(Posted.class, null);
        var fine = new Posted("p1", Instant.parse("2026-12-25T10:00:00.000000001Z"));
        var error = assertThrows(IllegalArgumentException.class, () -> EntityDb.snapshot(info, fine));
        assertEquals("Posted.at: 2026-12-25T10:00:00.000000001Z: a timestamp holds microseconds", error.getMessage());
    }
}
