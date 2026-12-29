// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.v2.Codecs;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#341: RFC 3339 section 5.6 timestamps. Unix time (86400 s a day): 2000-02-29T00:00:00Z is
 * 951782400.
 */
class TimestampTextTest {
    static final Instant BASE = Instant.ofEpochSecond(951_782_400L);

    @Test
    void offsetsAreNormalisedToUtc() {
        assertEquals(BASE, Values.instant("2000-02-29T02:00:00+02:00"));
        assertEquals(BASE, Values.instant("2000-02-28T18:30:00-05:30"));
    }

    @Test
    void lowerCaseTAndZ() {
        assertEquals(BASE, Values.instant("2000-02-29t00:00:00z"));
    }

    @Test
    void fractionPastTheSixthDigitIsCutOff() {
        assertEquals(BASE.plusNanos(123_456_000L), Values.instant("2000-02-29T00:00:00.123456789Z"));
    }

    @Test
    void impossibleValuesAreRefused() {
        assertNull(Values.instant("2026-02-31T00:00:00Z"));
        assertNull(Values.instant("2000-02-29T00:00:00"));
        assertNull(Values.instant("2000-02-29T00:00:00+24:00"));
        assertNull(Values.instant("2000-02-29T24:00:00Z"));
    }

    /** OliviaDB/oliviadb#363: Values.toJson refuses sub-microsecond instants; v2 Codecs.TIMESTAMP formats 6 digits. */
    @Test
    void subMicrosecondInstantEncodingContract() {
        Instant fine = BASE.plusNanos(123_456_789L);
        var ex = assertThrows(IllegalArgumentException.class, () -> Values.toJson(fine));
        assertTrue(ex.getMessage().contains("a timestamp holds microseconds"), ex.getMessage());

        Instant micros = fine.truncatedTo(ChronoUnit.MICROS);
        assertEquals("2000-02-29T00:00:00.123456Z", Values.toJson(micros).textValue());
        // v2 keeps 0.7 six-digit formatting so callers sending Instant.now() in 0.7.0 continue to succeed.
        assertEquals(
                "2000-02-29T00:00:00.123456Z", Codecs.TIMESTAMP.encode(fine).textValue());
    }
}
