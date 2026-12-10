// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/**
 * Issue 28: types are values the compiler checks and write the descriptors of the schema's layouts
 * (spec {@code schema.md} type descriptors: {@code string(n)}, {@code decimal(p,s)}, {@code uint16},
 * the JSON object of an enum or a reference), and an enum's stored codes are written once, in the
 * enum.
 */
class FieldTypeTest {
    enum Status implements Coded {
        OPEN("open", "O"),
        CLOSED("closed", "C");

        private final String wire;
        private final String code;

        Status(String wire, String code) {
            this.wire = wire;
            this.code = code;
        }

        @Override
        public String wire() {
            return wire;
        }

        @Override
        public String code() {
            return code;
        }
    }

    @Test
    void typesWriteTheirDescriptors() {
        assertEquals("string(3)", FieldType.string(3).text());
        assertEquals("string(3,ebcdic(37))", FieldType.string(3, "ebcdic(37)").text());
        assertEquals("decimal(18,2)", FieldType.decimal(18, 2).text());
        assertEquals("bytes(4)", FieldType.bytes(4).text());
        assertEquals("int16", FieldType.intOf(16).text());
        assertEquals("uint64", FieldType.uintOf(64).text());
        assertEquals("int64", FieldType.INT64.text());
        assertEquals("timestamp", FieldType.TIMESTAMP.text());
        assertThrows(IllegalArgumentException.class, () -> FieldType.intOf(24));
    }

    @Test
    void theConversionIsThatOfTheType() {
        ObjectMapper j = new ObjectMapper();
        assertEquals(
                new BigDecimal("1.50"),
                FieldType.decimal(18, 2).conv().apply(j.getNodeFactory().textNode("1.50")));
        assertEquals(7, FieldType.intOf(16).conv().apply(j.getNodeFactory().numberNode(7)));
        assertEquals(7L, FieldType.uintOf(32).conv().apply(j.getNodeFactory().numberNode(7)));
    }

    @Test
    void anEnumsDescriptorComesFromItsMembersAndTheirCodes() throws Exception {
        String t = FieldType.enumOf(Status.class).text();
        assertEquals(
                new ObjectMapper()
                        .readTree(
                                "{\"enum\":[{\"name\":\"open\",\"value\":\"O\"},{\"name\":\"closed\",\"value\":\"C\"}]}"),
                new ObjectMapper().readTree(t));
        assertEquals(
                Status.CLOSED,
                FieldType.enumOf(Status.class)
                        .conv()
                        .apply(new ObjectMapper().getNodeFactory().textNode("closed")));
        assertEquals(
                "{\"on_delete\":\"restrict\",\"ref\":\"Customer\"}",
                FieldType.ref("Customer", "restrict").text());
    }

    @Test
    void componentNamesFollowTheGeneratorsRule() {
        assertEquals("nextSeq", ModelType.property("next_seq"));
        assertEquals("number", ModelType.property("number"));
        assertEquals("class_", ModelType.property("class"));
        assertEquals("type_", ModelType.property("type"));
        assertEquals("a1B", ModelType.property("a1_b"));
    }
}
