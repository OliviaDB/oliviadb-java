// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The key text (design 4.2): each part is the UTF-8 text percent-encoded once, upper-case hex, as
 * the server writes it in paths and references: {@code A-Z a-z 0-9 - . _ :} stay, everything else
 * is encoded ({@code ~} too, which is the reserved marker of ordered addressing); parts of a level
 * are joined by {@code ,}, levels by {@code /}.
 */
public final class KeyText {
    private KeyText() {}

    private static boolean unreserved(int b) {
        return (b >= 'A' && b <= 'Z')
                || (b >= 'a' && b <= 'z')
                || (b >= '0' && b <= '9')
                || b == '-'
                || b == '.'
                || b == '_'
                || b == ':';
    }

    /** Percent-encodes one UTF-8 key part with upper-case hex for every byte but {@code A-Z a-z 0-9 - . _ :}. */
    public static String encodePart(String part) {
        var sb = new StringBuilder();
        for (byte raw : part.getBytes(StandardCharsets.UTF_8)) {
            int b = raw & 0xff;
            if (unreserved(b)) {
                sb.append((char) b);
            } else {
                sb.append('%').append("0123456789ABCDEF".charAt(b >> 4)).append("0123456789ABCDEF".charAt(b & 15));
            }
        }
        return sb.toString();
    }

    /** The inverse of {@link #encodePart}; refuses anything the encoder would not have written. */
    public static String decodePart(String text) {
        var out = new ByteArrayOutputStream();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '%') {
                String h = text.substring(i + 1, Math.min(i + 3, text.length()));
                if (!h.matches("[0-9A-Fa-f]{2}")) {
                    throw new WireException("key text has a bad percent escape near \""
                            + text.substring(i, Math.min(i + 3, text.length())) + "\"");
                }
                int v = Integer.parseInt(h, 16);
                // "%3A": what clients before 0.7.1 wrote for a colon.
                if (!h.equals(h.toUpperCase(java.util.Locale.ROOT)) || (unreserved(v) && v != ':')) {
                    throw new WireException("key text escape %" + h
                            + " is not canonical (upper-case hex, only for bytes that need it)");
                }
                out.write(v);
                i += 3;
            } else if (c < 128 && unreserved(c)) {
                out.write(c);
                i++;
            } else {
                throw new WireException("key text has the raw character '" + c + "', which must be percent-encoded");
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray()))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new WireException("a key part is not UTF-8 after decoding");
        }
    }

    /** Levels of parts to text. */
    public static String encode(List<List<String>> levels) {
        var ls = new ArrayList<String>();
        for (var level : levels) {
            ls.add(String.join(",", level.stream().map(KeyText::encodePart).toList()));
        }
        return String.join("/", ls);
    }

    /** Text to levels of parts; the inverse of {@link #encode}. */
    public static List<List<String>> parse(String text) {
        if (text.isEmpty()) {
            throw new WireException("a key has at least one level");
        }
        var levels = new ArrayList<List<String>>();
        for (var level : text.split("/", -1)) {
            levels.add(java.util.Arrays.stream(level.split(",", -1))
                    .map(KeyText::decodePart)
                    .toList());
        }
        return levels;
    }
}
