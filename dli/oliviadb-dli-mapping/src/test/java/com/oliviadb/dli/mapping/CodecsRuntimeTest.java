// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.Runtime;
import java.math.BigDecimal;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * Every numeric PICTURE case of the mapping in every runtime, against the bytes GnuCOBOL 3.2 stores
 * (ASCII: {@code -std=ibm}; little-endian with {@code -fbinary-byteorder=native}) and, for EBCDIC,
 * the representation of the Principles of Operation.
 */
class CodecsRuntimeTest {
    private static final Runtime E = Runtime.EBCDIC;
    private static final Runtime BE = Runtime.ASCII_BE;
    private static final Runtime LE = Runtime.ASCII_LE;

    private static byte[] h(String s) {
        return HexFormat.of().parseHex(s);
    }

    private record Case(Runtime rt, String value, String hex, boolean signed) {}

    @Test
    void zoned() {
        for (Case c : new Case[] {
            new Case(E, "120", "f1f2f0", false),
            new Case(E, "120", "f1f2c0", true),
            new Case(E, "-129", "f1f2d9", true),
            new Case(BE, "120", "313230", false),
            new Case(BE, "120", "313230", true),
            new Case(BE, "-129", "313279", true),
            new Case(LE, "120", "313230", false),
            new Case(LE, "-129", "313279", true)
        }) {
            byte[] b = h(c.hex);
            assertEquals(new BigDecimal(c.value), Codecs.decodeZoned(b, 0, b.length, 0, c.rt), c.toString());
            byte[] out = new byte[b.length];
            Codecs.encodeZoned(new BigDecimal(c.value), out, 0, b.length, 0, c.signed, c.rt);
            assertArrayEquals(b, out, c.toString());
        }
    }

    /**
     * SIGN IS LEADING without SEPARATE: the sign is in the zone of the first byte. ASCII bytes are GnuCOBOL 3.2's
     * ({@code -std=ibm}); EBCDIC follows the Language Reference, "SIGN clause".
     */
    @Test
    void zonedSignLeading() {
        for (Case c : new Case[] {
            new Case(E, "-123", "d0f0f1f2f3", true),
            new Case(E, "123", "c0f0f1f2f3", true),
            new Case(BE, "-123", "7030313233", true),
            new Case(BE, "123", "3030313233", true),
            new Case(LE, "-123", "7030313233", true)
        }) {
            byte[] b = h(c.hex);
            assertEquals(new BigDecimal(c.value), Codecs.decodeZoned(b, 0, b.length, 0, c.rt, true), c.toString());
            byte[] out = new byte[b.length];
            Codecs.encodeZoned(new BigDecimal(c.value), out, 0, b.length, 0, c.signed, c.rt, true);
            assertArrayEquals(b, out, c.toString());
        }
    }

    /**
     * COMP-5 is in the machine's byte order: little-endian in the ASCII runtimes (GnuCOBOL 3.2 on a little-endian
     * host), big-endian in EBCDIC (Language Reference, "USAGE clause", COMPUTATIONAL-5).
     */
    @Test
    void nativeBinary() {
        for (Case c : new Case[] {
            new Case(E, "120", "0078", true),
            new Case(BE, "120", "7800", true),
            new Case(LE, "120", "7800", true),
            new Case(BE, "-2", "feffffff", true),
            new Case(E, "-2", "fffffffe", true),
            new Case(BE, "513", "0102", false)
        }) {
            byte[] b = h(c.hex);
            assertEquals(
                    new BigDecimal(c.value),
                    Codecs.decodeBinary(b, 0, b.length, 0, c.signed, c.rt, true),
                    c.toString());
            byte[] out = new byte[b.length];
            Codecs.encodeBinary(new BigDecimal(c.value), out, 0, b.length, 0, c.signed, c.rt, true);
            assertArrayEquals(b, out, c.toString());
        }
    }

    @Segment(name = "S", database = "D", length = 7)
    private record Flagged(
            @Field(offset = 0, length = 5, type = FieldType.ZONED, signLeading = true)
            long a,

            @Field(offset = 5, length = 2, type = FieldType.BINARY, nativeOrder = true)
            long d) {}

    @Test
    void theMapperUsesTheFlags() {
        SegmentMapper<Flagged> m = SegmentMapper.of(Flagged.class, BE);
        byte[] b = h("70303132337800");
        assertEquals(new Flagged(-123, 120), m.read(b));
        assertArrayEquals(b, m.write(new Flagged(-123, 120)));
    }

    /** A sign in the first byte of a field not declared so: the message says what to do. */
    @Test
    void signInTheFirstByteIsNamed() {
        for (Case c : new Case[] {
            new Case(E, "", "c1f2f0", true), new Case(E, "", "d1f2f9", true), new Case(BE, "", "713239", true)
        }) {
            byte[] b = h(c.hex);
            CodecException e = assertThrows(CodecException.class, () -> Codecs.decodeZoned(b, 0, b.length, 0, c.rt));
            assertTrue(e.getMessage().contains("SIGN IS LEADING"), e.getMessage());
        }
    }

    @Test
    void packed() {
        for (Case c : new Case[] {
            new Case(E, "120", "120f", false),
            new Case(E, "-129", "129d", true),
            new Case(BE, "120", "120f", false),
            new Case(BE, "120", "120c", true),
            new Case(BE, "-129", "129d", true),
            new Case(LE, "-129", "129d", true)
        }) {
            byte[] b = h(c.hex);
            assertEquals(new BigDecimal(c.value), Codecs.decodePacked(b, 0, b.length, 0), c.toString());
            byte[] out = new byte[b.length];
            Codecs.encodePacked(new BigDecimal(c.value), out, 0, b.length, 0, c.signed);
            assertArrayEquals(b, out, c.toString());
        }
    }

    @Test
    void binary() {
        for (Case c : new Case[] {
            new Case(E, "120", "0078", false),
            new Case(E, "-129", "ff7f", true),
            new Case(E, "-129", "ffffff7f", true),
            new Case(BE, "120", "0078", false),
            new Case(BE, "-129", "ff7f", true),
            new Case(BE, "-129", "ffffff7f", true),
            new Case(LE, "120", "7800", false),
            new Case(LE, "-129", "7fff", true),
            new Case(LE, "-129", "7fffffff", true)
        }) {
            byte[] b = h(c.hex);
            assertEquals(new BigDecimal(c.value), Codecs.decodeBinary(b, 0, b.length, 0, c.signed, c.rt), c.toString());
            byte[] out = new byte[b.length];
            Codecs.encodeBinary(new BigDecimal(c.value), out, 0, b.length, 0, c.signed, c.rt);
            assertArrayEquals(b, out, c.toString());
        }
    }
}
