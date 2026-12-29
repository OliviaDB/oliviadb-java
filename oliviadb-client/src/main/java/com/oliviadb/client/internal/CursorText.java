// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * The text of a page cursor: {@code ol1.<base64url of [state, next]>.<checksum>}. The checksum is of the listing's
 * identity and of the text before it, so a cursor of another listing, and a cut or changed text, is none. It is a
 * guard against mistakes, not a signature. The other clients write the same form.
 */
public final class CursorText {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MARK = "ol1.";

    private CursorText() {}

    /** The text for the listing named by {@code listing} (strings and nulls). */
    public static String write(List<String> listing, String state, String next) {
        String body = MARK
                + Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(json(Arrays.asList(state, next)).getBytes(StandardCharsets.UTF_8));
        return body + "." + checksum(listing, body);
    }

    /** {@code [state, next]}, or empty when the text is not a cursor of this listing. */
    public static Optional<String[]> read(List<String> listing, String text) {
        int dot = text.lastIndexOf('.');
        if (!text.startsWith(MARK)
                || dot < MARK.length()
                || !text.substring(dot + 1).equals(checksum(listing, text.substring(0, dot)))) {
            return Optional.empty();
        }
        try {
            String[] parts =
                    JSON.readValue(Base64.getUrlDecoder().decode(text.substring(MARK.length(), dot)), String[].class);
            return parts != null && parts.length == 2 && parts[0] != null && parts[1] != null
                    ? Optional.of(parts)
                    : Optional.empty();
        } catch (IllegalArgumentException | java.io.IOException e) {
            return Optional.empty();
        }
    }

    /** FNV-1a, 64 bits: one changed byte always changes it. */
    private static String checksum(List<String> listing, String body) {
        long h = 0xcbf29ce484222325L;
        for (byte b : (json(listing) + "\n" + body).getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        return String.format("%016x", h);
    }

    private static String json(List<String> values) {
        try {
            return JSON.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
