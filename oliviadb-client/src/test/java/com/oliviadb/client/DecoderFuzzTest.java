// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.code_intelligence.jazzer.junit.FuzzTest;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Coverage-guided fuzzing (Jazzer) of the decoders of what a server sends: DESCRIBE and ROWS bodies of
 * the native protocol ({@link NativeClient#fuzzFrames}). Every input must decode or throw {@link
 * NativeClient.NativeProtocolException}, never another exception. A plain test run replays the inputs
 * in {@code src/test/resources/com/oliviadb/client/DecoderFuzzTestInputs/framesDecodeOrAreRefused}
 * (the seed, and every input that once failed); {@code JAZZER_FUZZ=1 mvn test -Dtest=DecoderFuzzTest}
 * fuzzes for {@code maxDuration}.
 */
class DecoderFuzzTest {
    private static byte[] seed() throws IOException {
        try (InputStream in = DecoderFuzzTest.class.getResourceAsStream(
                "DecoderFuzzTestInputs/framesDecodeOrAreRefused/seed-describe-rows")) {
            assertNotNull(in, "the seed input");
            return in.readAllBytes();
        }
    }

    @FuzzTest(maxDuration = "5m")
    void framesDecodeOrAreRefused(byte[] data) {
        NativeClient.fuzzFrames(data);
    }

    @Test
    void theSeedDecodesToOneNode() throws IOException {
        assertEquals(1, NativeClient.fuzzFrames(seed()));
    }

    /**
     * Found by the Rust client's fuzz target (its regression input rows-depth-without-parent): a node
     * deeper than one below the previous has no parent; the Java decoder threw IndexOutOfBoundsException.
     */
    @Test
    void aNodeWithoutAParentAtTheDepthAboveIsAProtocolError() throws IOException {
        byte[] s = seed();
        int n = ((s[1] & 0xFF) << 8) | (s[2] & 0xFF);
        Map.Entry<Long, NativeClient.Desc> d = NativeClient.describe(Arrays.copyOfRange(s, 3, 3 + n));
        byte[] rows = Arrays.copyOfRange(s, 3 + n + 3, s.length);
        // flags, version (8 bytes), base "Acct" (5 bytes), then the node: descriptor 1, depth 0.
        assertEquals(0, rows[15]);
        rows[15] = 2;
        NativeClient.Rows r = new NativeClient.Rows();
        r.frames.add(rows);
        r.frameDescs.add(Map.of(d.getKey(), d.getValue()));
        assertThrows(NativeClient.NativeProtocolException.class, () -> r.toJson(false));
    }

    /**
     * Found by Jazzer (input regression-date-beyond-localdate): a date field far outside LocalDate's
     * years threw DateTimeException. Dates are formatted as the other clients do, for any day.
     */
    @Test
    void aDateOutsideLocalDatesYearsIsFormatted() {
        // ISO 8601's proleptic Gregorian calendar: 0001-01-01 is day -719162 and 9999-12-31 day
        // 2932896 (as Python's datetime.date.toordinal gives them), so one day beyond each:
        assertEquals("0000-12-31", NativeClient.dateText(-719_163));
        assertEquals("1970-01-01", NativeClient.dateText(0));
        assertEquals("10000-01-01", NativeClient.dateText(2_932_897));
        // The fuzz input's day, about 1.33 billion years before the epoch (485331304448 / 365.2425).
        assertTrue(NativeClient.dateText(-485_331_304_448L).startsWith("-1328"));
    }

    /**
     * Found by Jazzer (input regression-length-overflows-int): a length near Integer.MAX_VALUE made
     * {@code p + n} overflow, passed the bounds check and threw IndexOutOfBoundsException.
     */
    @Test
    void aLengthNearTheIntLimitIsAProtocolError() {
        // A ROWS body: no head flags, then a node whose descriptor id is 0 and whose path is a
        // string of 2147483647 bytes (varint ff ff ff ff 07) that is not there.
        byte[] rows = {0, 0, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x07, 'x'};
        NativeClient.Rows r = new NativeClient.Rows();
        r.frames.add(rows);
        r.frameDescs.add(Map.of());
        assertThrows(NativeClient.NativeProtocolException.class, () -> r.entries());
    }

    /**
     * Found by Jazzer (input regression-depth-beyond-int): a node's depth varint of 2415902718 was cast
     * to a negative int, passed the check against the paths above it and indexed the path list.
     */
    @Test
    void aDepthBeyondTheIntRangeIsAProtocolError() throws IOException {
        byte[] s = seed();
        int n = ((s[1] & 0xFF) << 8) | (s[2] & 0xFF);
        Map.Entry<Long, NativeClient.Desc> d = NativeClient.describe(Arrays.copyOfRange(s, 3, 3 + n));
        byte[] rows = Arrays.copyOfRange(s, 3 + n + 3, s.length);
        // The node's depth (one byte 0 at 15) replaced by the varint fe ff ff ff 08.
        assertEquals(0, rows[15]);
        byte[] big = {(byte) 0xfe, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x08};
        byte[] bad = new byte[rows.length + 4];
        System.arraycopy(rows, 0, bad, 0, 15);
        System.arraycopy(big, 0, bad, 15, 5);
        System.arraycopy(rows, 16, bad, 20, rows.length - 16);
        NativeClient.Rows r = new NativeClient.Rows();
        r.frames.add(bad);
        r.frameDescs.add(Map.of(d.getKey(), d.getValue()));
        assertThrows(NativeClient.NativeProtocolException.class, () -> r.toJson(false));
    }
}
