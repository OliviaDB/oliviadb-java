// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * The encodings' rules (Principles of Operation, "Decimal-Number Formats" and
 * "Binary-Integer Representation"): every plus and minus sign code is read, the preferred
 * codes are written, invalid digits and signs and values that do not fit are refused.
 */
class CodecsTest {
    static byte[] h(String s) {
        return HexFormat.of().parseHex(s);
    }

    @Test
    void packedSigns() {
        for (String s : new String[] {"A", "C", "E", "F"}) {
            assertEquals(new BigDecimal("1.23"), Codecs.decodePacked(h("123" + s), 0, 2, 2));
        }
        for (String s : new String[] {"B", "D"}) {
            assertEquals(new BigDecimal("-1.23"), Codecs.decodePacked(h("123" + s), 0, 2, 2));
        }
        assertThrows(CodecException.class, () -> Codecs.decodePacked(h("1239"), 0, 2, 0));
        assertThrows(CodecException.class, () -> Codecs.decodePacked(h("1A3C"), 0, 2, 0));
        byte[] b = new byte[3];
        Codecs.encodePacked(new BigDecimal("-12.34"), b, 0, 3, 2, true);
        assertArrayEquals(h("01234D"), b);
        Codecs.encodePacked(new BigDecimal("12.34"), b, 0, 3, 2, false);
        assertArrayEquals(h("01234F"), b);
        assertThrows(
                CodecException.class, () -> Codecs.encodePacked(new BigDecimal("123456"), new byte[3], 0, 3, 0, true));
        assertThrows(
                CodecException.class, () -> Codecs.encodePacked(new BigDecimal("1.234"), new byte[3], 0, 3, 2, true));
    }

    @Test
    void zonedAndBinary() {
        assertEquals(new BigDecimal("-123"), Codecs.decodeZoned(h("F1F2D3"), 0, 3, 0));
        assertEquals(new BigDecimal("123"), Codecs.decodeZoned(h("F1F2F3"), 0, 3, 0));
        assertThrows(CodecException.class, () -> Codecs.decodeZoned(h("F1C2F3"), 0, 3, 0));
        byte[] b = new byte[3];
        Codecs.encodeZoned(new BigDecimal("-1.23"), b, 0, 3, 2, true);
        assertArrayEquals(h("F1F2D3"), b);
        assertEquals(new BigDecimal("-2"), Codecs.decodeBinary(h("FFFE"), 0, 2, 0, true));
        assertEquals(new BigDecimal("65534"), Codecs.decodeBinary(h("FFFE"), 0, 2, 0, false));
        Codecs.encodeBinary(new BigDecimal("-2"), b, 0, 2, 0, true);
        assertArrayEquals(h("FFFE"), java.util.Arrays.copyOf(b, 2));
        assertThrows(
                CodecException.class, () -> Codecs.encodeBinary(new BigDecimal("32768"), new byte[2], 0, 2, 0, true));
    }
}
