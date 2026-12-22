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

    /** A sign in the first byte (SIGN IS LEADING) is refused by the name of the clause. */
    @Test
    void signLeadingIsNamed() {
        for (Case c : new Case[] {
            new Case(E, "", "c1f2f0", true), new Case(E, "", "d1f2f9", true), new Case(BE, "", "713239", true)
        }) {
            byte[] b = h(c.hex);
            CodecException e = assertThrows(CodecException.class, () -> Codecs.decodeZoned(b, 0, b.length, 0, c.rt));
            assertTrue(e.getMessage().contains("SIGN IS LEADING is not supported"), e.getMessage());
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
