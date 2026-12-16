// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#311: a watch of the key {@code "*"} encoded as a literal ({@code %2A}) is
 * refused, because no wildcard grant matches it and the server would accept the watch and deliver
 * nothing; a wildcard level (what a generated pattern makes) is not refused.
 */
class WatchPatternTest {
    record Watched(Path path) implements CanWatch<Object> {
        @Override
        public Map<String, ModelType<? extends Object>> watchTypes() {
            return Map.of();
        }
    }

    @Test
    void aLiteralStarKeyIsRefusedAndAWildcardLevelIsNot() {
        Path literal =
                Path.root("Customer").level("*").child("Account").level("%2A").child("Posting");
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> new Db.WatchReq<Object>(null, List.of(new Watched(literal))));
        assertTrue(e.getMessage().contains("pattern"), e.getMessage());
        Path wildcard =
                Path.root("Customer").level("*").child("Account").level("*").child("Posting");
        assertDoesNotThrow(() -> new Db.WatchReq<Object>(null, List.of(new Watched(wildcard))));
        assertEquals("Customer/*/Account/*/Posting", wildcard.text());
    }
}
