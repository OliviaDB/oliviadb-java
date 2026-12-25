// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.dli.Runtime;
import java.math.BigDecimal;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * SIGN ... SEPARATE (OliviaDB/oliviadb#965). The ASCII bytes are what GnuCOBOL 3.2 stores for these values; the
 * EBCDIC ones have the characters {@code +} and {@code -} (Enterprise COBOL Language Reference, "SIGN clause").
 */
class SeparateSignTest {
    @Segment(name = "S", database = "D", length = 12)
    record Separate(
            @Field(offset = 0, length = 6, type = FieldType.ZONED, scale = 2, signSeparate = true)
            BigDecimal t,

            @Field(offset = 6, length = 6, type = FieldType.ZONED, signLeading = true, signSeparate = true)
            long l) {}

    private static void both(Runtime rt, String t, long l, String hex) {
        SegmentMapper<Separate> m = SegmentMapper.of(Separate.class, rt);
        byte[] b = HexFormat.of().parseHex(hex);
        assertEquals(new Separate(new BigDecimal(t), l), m.read(b));
        assertArrayEquals(b, m.write(new Separate(new BigDecimal(t), l)));
    }

    @Test
    void readsAndWritesTheSeparateSign() {
        both(Runtime.ASCII_BE, "-123.45", -12345, "31323334352d2d3132333435");
        both(Runtime.ASCII_LE, "7.50", 750, "30303735302b2b3030373530");
        both(Runtime.EBCDIC, "-123.45", 123, "f1f2f3f4f5604ef0f0f1f2f3");
    }

    @Test
    void refusesWhatTheItemCannotHold() {
        SegmentMapper<Separate> m = SegmentMapper.of(Separate.class, Runtime.ASCII_BE);
        assertThrows(CodecException.class, () -> m.write(new Separate(new BigDecimal("1000.00"), 0)));
        assertThrows(CodecException.class, () -> m.write(new Separate(BigDecimal.ZERO, 100000)));
        assertThrows(CodecException.class, () -> m.read(HexFormat.of().parseHex("313233343520" + "2b3030303030")));
    }
}
