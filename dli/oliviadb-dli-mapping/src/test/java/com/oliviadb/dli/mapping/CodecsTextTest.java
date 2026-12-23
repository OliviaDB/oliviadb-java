// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import org.junit.jupiter.api.Test;

/** A character the code page cannot hold is refused, never replaced (OliviaDB/oliviadb#938). */
class CodecsTextTest {
    @Test
    void refusesWhatTheCodePageCannotHold() {
        for (String[] c : new String[][] {
            {"IBM037", "€uro", "U+20AC"},
            {"IBM037", "日本語", "U+65E5"},
            {"ISO-8859-1", "Łódź", "U+0141"},
            {"ISO-8859-1", "a\uD83D\uDE00", "U+1F600"},
            {"IBM037", "x\uD800", "U+D800"},
        }) {
            byte[] b = new byte[10];
            CodecException e =
                    assertThrows(CodecException.class, () -> Codecs.encodeChar(c[1], b, 0, 10, Charset.forName(c[0])));
            assertTrue(e.getMessage().contains(c[2] + " is not in code page " + c[0]), e.getMessage());
        }
    }

    @Test
    void keepsWhatItCanHold() {
        byte[] b = new byte[10];
        Charset cs = Charset.forName("IBM037");
        Codecs.encodeChar("Zoë", b, 0, 10, cs);
        assertEquals("Zoë", Codecs.decodeChar(b, 0, 10, cs));
    }
}
