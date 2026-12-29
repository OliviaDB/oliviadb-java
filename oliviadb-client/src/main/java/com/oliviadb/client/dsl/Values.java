// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Values as the network API's JSON writes them, and the conversions generated tables name. */
public final class Values {
    private Values() {}

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final Pattern INT = Pattern.compile("-?\\d+");
    private static final Pattern DEC = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)");
    private static final Pattern TS = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2})[Tt](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d+))?" + "(?:[Zz]|([+-])(\\d{2}):(\\d{2}))");
    private static final DateTimeFormatter TS_TEXT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);
    private static final BigInteger MAX_EXACT = BigInteger.ONE.shiftLeft(53);

    /** {@code string(n)}, {@code text}, and a masked value. */
    public static final Function<JsonNode, Object> STR = v -> v.isTextual() ? v.textValue() : null;
    /** {@code int8..int32}, {@code uint8..uint16}. */
    public static final Function<JsonNode, Object> INT32 = v -> {
        BigInteger b = integer(v);
        return b == null || b.bitLength() > 31 ? null : b.intValue();
    };
    /** {@code int64}, {@code uint32}. */
    public static final Function<JsonNode, Object> INT64 = v -> {
        BigInteger b = integer(v);
        return b == null || b.bitLength() > 63 ? null : b.longValue();
    };
    /** {@code uint64}. */
    public static final Function<JsonNode, Object> UINT64 = Values::integer;

    /** {@code float64} decoder reading a JSON number as {@link Double}. */
    public static final Function<JsonNode, Object> FLOAT64 = v -> v.isNumber() ? v.doubleValue() : null;
    /** {@code bool} decoder reading a JSON boolean as {@link Boolean}. */
    public static final Function<JsonNode, Object> BOOL = v -> v.isBoolean() ? v.booleanValue() : null;
    /** {@code decimal(p,s)}: exact, from the text the network API writes. */
    public static final Function<JsonNode, Object> DECIMAL = v -> {
        String s = v.isNumber() ? v.asText() : v.isTextual() ? v.textValue() : null;
        return s != null && DEC.matcher(s).matches() ? new BigDecimal(s) : null;
    };

    /** {@code date} decoder reading ISO {@code YYYY-MM-DD} text as {@link LocalDate}. */
    public static final Function<JsonNode, Object> DATE = v -> {
        try {
            return v.isTextual() && v.textValue().length() == 10 ? LocalDate.parse(v.textValue()) : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    };
    /**
     * {@code timestamp}: a UTC instant holding microseconds at most. When writing through {@link #toJson(Object)}
     * (used by {@code com.oliviadb.client.dsl} and {@code com.oliviadb.client.model}), an {@link Instant} with
     * sub-microsecond nanoseconds (such as {@code Instant.now()} on JDK 17+) is refused with
     * {@link IllegalArgumentException}; truncate with {@code instant.truncatedTo(ChronoUnit.MICROS)} first.
     */
    public static final Function<JsonNode, Object> TIMESTAMP = v -> v.isTextual() ? instant(v.textValue()) : null;

    /** {@code bytes} decoder reading hexadecimal text as {@code byte[]}. */
    public static final Function<JsonNode, Object> BYTES = v -> {
        try {
            return v.isTextual() ? HexFormat.of().parseHex(v.textValue()) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    };
    /** {@code ref} decoder wrapping wire reference text in a {@link Ref}. */
    public static final Function<JsonNode, Object> REF = v -> v.isTextual() ? new Ref<>(v.textValue()) : null;

    /** A generated enum: its member whose schema name the value is. */
    public static <E extends Enum<E> & Wire> Function<JsonNode, Object> enumOf(E[] members) {
        return v -> {
            if (!v.isTextual()) {
                return null;
            }
            for (E e : members) {
                if (e.wire().equals(v.textValue())) {
                    return e;
                }
            }
            return null;
        };
    }

    private static BigInteger integer(JsonNode v) {
        if (v.isIntegralNumber()) {
            return v.bigIntegerValue();
        }
        if (v.isTextual() && INT.matcher(v.textValue()).matches()) {
            return new BigInteger(v.textValue());
        }
        return null;
    }

    /**
     * RFC 3339 5.6: {@code YYYY-MM-DDTHH:MM:SS[.f+]} with {@code Z} or an offset ({@code +02:00}, normalised to
     * UTC), lower-case {@code t} and {@code z} allowed; digits past the sixth are cut off; null for any other
     * text (OliviaDB/oliviadb#341).
     */
    public static Instant instant(String s) {
        Matcher m = TS.matcher(s);
        if (!m.matches()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(m.group(1));
            // 24:61:99 was added up to the next day instead of refused (OliviaDB/oliviadb#341).
            if (Integer.parseInt(m.group(2)) > 23
                    || Integer.parseInt(m.group(3)) > 59
                    || Integer.parseInt(m.group(4)) > 59) {
                return null;
            }
            String frac = m.group(5) == null ? "" : m.group(5);
            long us = Long.parseLong((frac + "000000").substring(0, 6));
            long offset = 0;
            if (m.group(6) != null) {
                int oh = Integer.parseInt(m.group(7));
                int om = Integer.parseInt(m.group(8));
                if (oh > 23 || om > 59) {
                    return null;
                }
                offset = (oh * 3600L + om * 60L) * (m.group(6).equals("-") ? -1 : 1);
            }
            long secs = d.toEpochDay() * 86400
                    - offset
                    + Integer.parseInt(m.group(2)) * 3600L
                    + Integer.parseInt(m.group(3)) * 60L
                    + Integer.parseInt(m.group(4));
            return Instant.ofEpochSecond(secs, us * 1000);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * A value as the network API's JSON writes it. An {@link Instant} must have microsecond precision at most
     * ({@code t.getNano() % 1000 == 0}); sub-microsecond nanoseconds are refused with
     * {@link IllegalArgumentException} before sending (truncate with {@code truncatedTo(ChronoUnit.MICROS)}).
     */
    public static JsonNode toJson(Object v) {
        if (v == null) {
            return F.nullNode();
        }
        if (v instanceof BigDecimal d) {
            return F.textNode(d.toPlainString());
        }
        if (v instanceof Instant t) {
            if (t.getNano() % 1000 != 0) {
                throw new IllegalArgumentException(t + ": a timestamp holds microseconds");
            }
            return F.textNode(TS_TEXT.format(t));
        }
        if (v instanceof LocalDate d) {
            return F.textNode(d.toString());
        }
        if (v instanceof Ref<?> r) {
            return F.textNode(r.text());
        }
        if (v instanceof byte[] b) {
            return F.textNode(HexFormat.of().formatHex(b));
        }
        if (v instanceof Wire w) {
            return F.textNode(w.wire());
        }
        if (v instanceof Boolean b) {
            return F.booleanNode(b);
        }
        if (v instanceof Double d) {
            return F.numberNode(d);
        }
        if (v instanceof Integer i) {
            return F.numberNode(i);
        }
        if (v instanceof Long l) {
            return toJson(BigInteger.valueOf(l));
        }
        if (v instanceof BigInteger b) {
            return b.abs().compareTo(MAX_EXACT) < 0 ? F.numberNode(b.longValue()) : F.textNode(b.toString());
        }
        if (v instanceof String s) {
            return F.textNode(s);
        }
        throw new IllegalArgumentException(
                "not a value of the schema: " + v.getClass().getName());
    }

    /** A key part's text in a path (before percent-encoding). */
    public static String keyText(Object v) {
        JsonNode j = toJson(v);
        return j.isTextual() ? j.textValue() : j.toString();
    }
}
