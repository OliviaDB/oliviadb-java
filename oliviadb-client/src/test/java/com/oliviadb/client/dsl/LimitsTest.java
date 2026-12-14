// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.OliviaDbException.InvalidRequestException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#120: a value that breaks its type's constraint is refused before it is sent, with the
 * answer the server gives (422 invalid-request, field). The expected texts are the server's own (core
 * oliviadb-schema/src/codec.rs: put_text, parse_decimal, put_be).
 */
class LimitsTest {
    private static InvalidRequestException refused(String limit, Object value) {
        return assertThrows(InvalidRequestException.class, () -> Limits.check("f", limit, value));
    }

    @Test
    void stringCountsUtf8BytesLikeTheServer() {
        assertDoesNotThrow(() -> Limits.check("f", "string(40)", "x".repeat(40)));
        InvalidRequestException e = refused("string(40)", "x".repeat(41));
        assertEquals("f: 41 bytes of UTF-8, at most 40", e.detail());
        assertEquals(422, e.status());
        assertEquals("f", e.field().orElseThrow());
        assertDoesNotThrow(() -> Limits.check("f", "string(40)", "é".repeat(20)));
        assertEquals(
                "f: 42 bytes of UTF-8, at most 40",
                refused("string(40)", "é".repeat(21)).detail());
    }

    @Test
    void decimalFractionDigitsAndPrecision() {
        assertDoesNotThrow(() -> Limits.check("f", "decimal(9,2)", new BigDecimal("1234567.89")));
        assertDoesNotThrow(() -> Limits.check("f", "decimal(9,2)", new BigDecimal("-0.5")));
        assertEquals(
                "f: \"1.234\" has more than 2 fraction digits",
                refused("decimal(9,2)", new BigDecimal("1.234")).detail());
        assertEquals(
                "f: \"12345678\" has more than 9 digits",
                refused("decimal(9,2)", new BigDecimal("12345678")).detail());
    }

    @Test
    void integerRangesBytesAndNoLimit() {
        assertDoesNotThrow(() -> Limits.check("f", "int8", (byte) -128));
        assertEquals("f: 128 is outside -128..=127", refused("int8", 128).detail());
        assertEquals("f: -1 is outside 0..=255", refused("uint8", -1).detail());
        assertEquals(
                "f: 3 bytes, bytes(4) wants 4", refused("bytes(4)", new byte[3]).detail());
        assertDoesNotThrow(
                () -> Limits.check("f", "uint64", BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)));
        assertDoesNotThrow(() -> Limits.check("f", null, "anything"));
        assertEquals(null, Limits.of("text"));
        assertEquals("string(8)", Limits.of("string(8)"));
    }

    @Test
    void aModelsEncodeRefusesBeforeSending() {
        F label = F.of("label", FieldType.string(3), true);
        assertEquals("string(3)", label.limit());
        Map<String, F> defs = Map.of("label", label);
        assertDoesNotThrow(() -> ModelType.encode(
                defs,
                Map.of("label", "abc"),
                new com.fasterxml.jackson.databind.node.ObjectNode(
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance)));
        assertThrows(
                InvalidRequestException.class,
                () -> ModelType.encode(
                        defs,
                        Map.of("label", "abcd"),
                        new com.fasterxml.jackson.databind.node.ObjectNode(
                                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance)));
    }
}
