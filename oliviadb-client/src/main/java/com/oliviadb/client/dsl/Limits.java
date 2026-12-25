// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.OliviaDbException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The constraints of the schema's types, checked before a value is sent: a string's UTF-8 bytes or characters,
 * a decimal's digits and fraction digits, an integer's range, a byte string's length. The server
 * checks the same on every write (422 {@code invalid-request}); this check gives the same answer
 * ({@link OliviaDbException.InvalidRequestException}, with {@link OliviaDbException#field()}) without the
 * round trip, and inside a transaction before anything is sent.
 */
final class Limits {
    private static final Pattern TYPE =
            Pattern.compile("(string|bytes)\\((\\d+)( chars)?(?:,.*)?\\)|decimal\\((\\d+),(\\d+)\\)|(u?)int(\\d+)");

    private Limits() {}

    /** The constraint a type descriptor carries, or null (text, dates, enums, booleans, floats). */
    static String of(String type) {
        return TYPE.matcher(type).matches() ? type : null;
    }

    /** Refuses a value that breaks the limit; null limit or value: nothing to check. */
    static void check(String field, String limit, Object value) {
        if (limit == null || value == null) {
            return;
        }
        Matcher m = TYPE.matcher(limit);
        if (!m.matches()) {
            return;
        }
        String why = null;
        if ("string".equals(m.group(1)) && value instanceof String s) {
            // a chars limit counts code points, not UTF-16 units (spec schema.md 4.17)
            boolean chars = m.group(3) != null;
            int size = chars ? s.codePointCount(0, s.length()) : s.getBytes(StandardCharsets.UTF_8).length;
            if (size > Integer.parseInt(m.group(2))) {
                why = size + (chars ? " characters" : " bytes of UTF-8") + ", at most " + m.group(2);
            }
        } else if ("bytes".equals(m.group(1)) && value instanceof byte[] b) {
            int n = Integer.parseInt(m.group(2));
            if (b.length != n) {
                why = b.length + " bytes, bytes(" + n + ") wants " + n;
            }
        } else if (m.group(4) != null && value instanceof BigDecimal d) {
            int precision = Integer.parseInt(m.group(4));
            int scale = Integer.parseInt(m.group(5));
            if (d.scale() > scale) {
                why = "\"" + d.toPlainString() + "\" has more than " + scale + " fraction digits";
            } else {
                BigInteger unscaled = d.setScale(scale).unscaledValue().abs();
                int digits = unscaled.signum() == 0 ? 0 : unscaled.toString().length();
                if (digits > precision) {
                    why = "\"" + d.toPlainString() + "\" has more than " + precision + " digits";
                }
            }
        } else if (m.group(7) != null && value instanceof Number n && !(value instanceof BigDecimal)) {
            boolean unsigned = !m.group(6).isEmpty();
            int bits = Integer.parseInt(m.group(7));
            BigInteger v = n instanceof BigInteger bi ? bi : BigInteger.valueOf(n.longValue());
            if (unsigned && bits == 64 && n instanceof Long) {
                return; // a Long carries an unsigned 64-bit value in its bit pattern
            }
            BigInteger lo = unsigned
                    ? BigInteger.ZERO
                    : BigInteger.ONE.shiftLeft(bits - 1).negate();
            BigInteger hi = unsigned
                    ? BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE)
                    : BigInteger.ONE.shiftLeft(bits - 1).subtract(BigInteger.ONE);
            if (v.compareTo(lo) < 0 || v.compareTo(hi) > 0) {
                why = v + " is outside " + lo + "..=" + hi;
            }
        }
        if (why != null) {
            ObjectNode p = JsonNodeFactory.instance.objectNode();
            p.put("type", "https://olivia-db.com/problems/invalid-request");
            p.put("title", "invalid request");
            p.put("status", 422);
            p.put("detail", field + ": " + why);
            p.put("field", field);
            if ("string".equals(m.group(1))) {
                p.put("limit", Integer.parseInt(m.group(2)));
            }
            p.put("retryable", false);
            throw OliviaDbException.of(422, p);
        }
    }
}
