// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Scenario "chars" (OliviaDB/oliviadb#647; spec schema.md 4.17, sdk-dsl.md 1): a {@code chars} limit counts Unicode
 * scalar values, so the same texts pass and fail in every SDK.
 */
class CharsLimitTest {
    private static final String SMILE = "\uD83D\uDE00"; // 1 character, 2 UTF-16 units, 4 bytes
    private static final String E = "e\u0301"; // 2 characters (a combining mark), 3 bytes
    private static final String THUMB = "\uD83D\uDC4D\uD83C\uDFFD"; // 2 characters, 4 UTF-16 units, 8 bytes

    @Test
    void aCharsLimitCountsCodePointsAndAPlainOneBytes() {
        for (var type : List.of(FieldType.stringChars(4), FieldType.stringChars(4, "ebcdic(37)"))) {
            for (String ok : List.of(SMILE.repeat(4), E + E, THUMB + THUMB, "abcd")) {
                assertDoesNotThrow(() -> Limits.check("nick", Limits.of(type.text()), ok), ok);
            }
            for (String bad : List.of(SMILE.repeat(5), E + E + "e", "abcde")) {
                var x = assertThrows(
                        OliviaDbException.InvalidRequestException.class,
                        () -> Limits.check("nick", Limits.of(type.text()), bad),
                        bad);
                assertEquals("nick", x.field().orElseThrow());
                assertEquals(4, x.problem().path("limit").asInt());
            }
        }
        assertDoesNotThrow(() -> Limits.check("code", "string(4)", SMILE));
        assertDoesNotThrow(() -> Limits.check("code", "string(4,ebcdic(37))", "abcd"));
        assertThrows(OliviaDbException.class, () -> Limits.check("code", "string(4)", SMILE + "a"));
        assertThrows(OliviaDbException.class, () -> Limits.check("code", "string(4,ebcdic(37))", "abcde"));
    }

    @Test
    void aWideningToCharactersReadsBothWays() {
        assertTrue(ModelType.compatible("string(4)", "string(4 chars)"));
        assertTrue(ModelType.compatible("string(4)", "string(9 chars)"));
        assertTrue(ModelType.compatible("string(4 chars)", "string(4)"));
        assertTrue(ModelType.compatible("string(4 chars)", "string(9 chars)"));
        assertTrue(ModelType.compatible("string(4,ebcdic(37))", "string(4 chars,ebcdic(37))"));
        assertFalse(ModelType.compatible("string(8)", "string(4 chars)"));
        assertFalse(ModelType.compatible("string(4)", "string(8)"));
        assertFalse(ModelType.compatible("string(4)", "string(4 chars,ebcdic(37))"));
    }
}
