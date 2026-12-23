// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;

/** Text in a runtime's code page. */
public final class Text {
    private Text() {}

    /**
     * The bytes of {@code s} in {@code cs}. A character the code page cannot hold is refused: replaced by the
     * substitute byte, it would be stored as another text and two keys would become one.
     *
     * @param s the text
     * @param cs the code page
     * @return its bytes
     * @throws IllegalArgumentException naming the first such character and the code page
     */
    public static byte[] encode(String s, Charset cs) {
        CharsetEncoder encoder = cs.newEncoder();
        try {
            ByteBuffer out = encoder.encode(CharBuffer.wrap(s));
            byte[] bytes = new byte[out.remaining()];
            out.get(bytes);
            return bytes;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(
                    "\"" + s + "\": U+" + String.format("%04X", first(s, cs.newEncoder())) + " is not in code page "
                            + cs.name(),
                    e);
        }
    }

    private static int first(String s, CharsetEncoder encoder) {
        return s.codePoints()
                .filter(c -> !encoder.canEncode(new String(Character.toChars(c))))
                .findFirst()
                .orElse(0xFFFD);
    }
}
