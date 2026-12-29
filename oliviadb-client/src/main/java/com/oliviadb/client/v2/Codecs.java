// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** The codecs of the scalar types, and the readers of a node's {@code fields}. */
public final class Codecs {
    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final BigInteger SAFE = BigInteger.ONE.shiftLeft(53);

    private Codecs() {}

    private record Fn<T>(String name, Function<JsonNode, T> dec, Function<T, JsonNode> enc) implements Codec<T> {
        @Override
        public T decode(JsonNode v) {
            return dec.apply(v);
        }

        @Override
        public JsonNode encode(T t) {
            return enc.apply(t);
        }
    }

    private static WireException bad(String what, JsonNode v) {
        return new WireException(what + ": cannot read " + v);
    }

    /** Wire codec for UTF-8 {@link String} values. */
    public static final Codec<String> STRING = new Fn<>(
            "string",
            v -> {
                if (!v.isTextual()) {
                    throw bad("string", v);
                }
                return v.textValue();
            },
            F::textNode);

    /** Wire codec for JSON {@link Boolean} values. */
    public static final Codec<Boolean> BOOL = new Fn<>(
            "bool",
            v -> {
                if (!v.isBoolean()) {
                    throw bad("bool", v);
                }
                return v.booleanValue();
            },
            F::booleanNode);

    /** Wire codec for 64-bit IEEE-754 {@link Double} numbers. */
    public static final Codec<Double> F64 = new Fn<>(
            "f64",
            v -> {
                if (!v.isNumber()) {
                    throw bad("f64", v);
                }
                return v.doubleValue();
            },
            F::numberNode);

    /** Exact text only: a JSON number may already have been rounded by a reader. */
    public static final Codec<BigDecimal> DECIMAL = new Fn<>(
            "decimal",
            v -> {
                if (!v.isTextual()) {
                    throw bad("decimal (a string)", v);
                }
                return Decimals.parse(v.textValue());
            },
            d -> F.textNode(d.toPlainString()));

    /** Wire codec for ISO-8601 calendar dates ({@code YYYY-MM-DD}). */
    public static final Codec<LocalDate> DATE = new Fn<>(
            "date",
            v -> {
                try {
                    if (v.isTextual() && v.textValue().matches("\\d{4}-\\d{2}-\\d{2}")) {
                        return LocalDate.parse(v.textValue());
                    }
                } catch (DateTimeParseException e) {
                    // falls through to the refusal
                }
                throw bad("date", v);
            },
            d -> F.textNode(d.toString()));

    /**
     * RFC 3339 with an offset (lower-case {@code t} and {@code z} allowed), normalised to UTC. Encoding formats
     * to six fractional digits (truncating sub-microsecond nanoseconds, kept for 0.7 compatibility); decoding
     * cuts off digits past the sixth.
     */
    public static final Codec<Instant> TIMESTAMP = new Fn<>(
            "timestamp",
            v -> {
                // The one parser of the client: RFC 3339 5.6, with seconds; OffsetDateTime.parse took a time without.
                if (v.isTextual()) {
                    var t = com.oliviadb.client.dsl.Values.instant(v.textValue());
                    if (t != null) {
                        return t;
                    }
                }
                throw bad("timestamp (RFC 3339 with an offset)", v);
            },
            t -> F.textNode(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'")
                    .withZone(java.time.ZoneOffset.UTC)
                    .format(t)));

    /** Wire codec for raw byte arrays encoded as lower-case hexadecimal strings. */
    public static final Codec<byte[]> BYTES = new Fn<>(
            "bytes",
            v -> {
                if (!v.isTextual()
                        || v.textValue().length() % 2 != 0
                        || !v.textValue().matches("[0-9a-fA-F]*")) {
                    throw bad("bytes (hex)", v);
                }
                return HexFormat.of().parseHex(v.textValue());
            },
            b -> F.textNode(HexFormat.of().formatHex(b)));

    /** Read-only wire codec for profile-masked display text; encoding throws {@link WireException}. */
    public static final Codec<Masked> MASKED = new Fn<>(
            "masked",
            v -> {
                if (!v.isTextual()) {
                    throw bad("masked text", v);
                }
                return new Masked(v.textValue());
            },
            m -> {
                throw new WireException("a masked value is display text and is never written back");
            });

    /** A reference to a node of type {@code T}, as text. */
    public static <T> Codec<Ref<T>> ref() {
        return new Fn<>(
                "ref",
                v -> {
                    if (!v.isTextual()) {
                        throw bad("reference", v);
                    }
                    return new Ref<>(v.textValue());
                },
                r -> F.textNode(r.text()));
    }

    /** An enum: the constants by their wire names. */
    public static <E extends Enum<E>> Codec<E> enumOf(Class<E> type, Function<E, String> wire) {
        var members = Arrays.stream(type.getEnumConstants()).map(wire).toList();
        return new Fn<>(
                "enum(" + String.join("|", members) + ")",
                v -> {
                    if (v.isTextual()) {
                        for (var e : type.getEnumConstants()) {
                            if (wire.apply(e).equals(v.textValue())) {
                                return e;
                            }
                        }
                    }
                    throw bad("one of " + String.join(", ", members), v);
                },
                e -> F.textNode(wire.apply(e)));
    }

    /** An integer of {@code bits} bits (at most 63, or 64 unsigned: use {@link #u64()}) as a {@code long}. */
    public static Codec<Long> intRange(int bits, boolean signed) {
        if (bits > 63) {
            throw new IllegalArgumentException(
                    "use u64() for 64-bit unsigned and intRange(64, true) is not needed: a long holds i64");
        }
        var name = (signed ? "i" : "u") + bits;
        var lo = signed ? BigInteger.ONE.shiftLeft(bits - 1).negate() : BigInteger.ZERO;
        var hi = signed
                ? BigInteger.ONE.shiftLeft(bits - 1).subtract(BigInteger.ONE)
                : BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
        return new Fn<>(name, v -> inRange(name, v, lo, hi).longValueExact(), n -> F.numberNode(n));
    }

    /** An integer of at most 32 bits signed or 16 unsigned, as an {@code int}. */
    public static Codec<Integer> smallInt(int bits, boolean signed) {
        if (signed ? bits > 32 : bits > 16) {
            throw new IllegalArgumentException("an int holds int32 and uint16 at most");
        }
        var c = intRange(bits, signed);
        return new Fn<>(c.name(), v -> Math.toIntExact(c.decode(v)), n -> c.encode(n.longValue()));
    }

    /** A signed 64-bit integer as a {@code long}; beyond 2^53 it is written as a string. */
    public static Codec<Long> i64() {
        var lo = BigInteger.valueOf(Long.MIN_VALUE);
        var hi = BigInteger.valueOf(Long.MAX_VALUE);
        return new Fn<>("i64", v -> inRange("i64", v, lo, hi).longValueExact(), n -> big(BigInteger.valueOf(n)));
    }

    /** An unsigned 64-bit integer as a {@link BigInteger}; beyond 2^53 it is written as a string. */
    public static Codec<BigInteger> u64() {
        var hi = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
        return new Fn<>("u64", v -> inRange("u64", v, BigInteger.ZERO, hi), Codecs::big);
    }

    private static JsonNode big(BigInteger n) {
        return n.abs().compareTo(SAFE) >= 0 ? F.textNode(n.toString()) : F.numberNode(n.longValueExact());
    }

    private static BigInteger inRange(String name, JsonNode v, BigInteger lo, BigInteger hi) {
        BigInteger n;
        if (v.isIntegralNumber()) {
            n = v.bigIntegerValue();
        } else if (v.isTextual() && v.textValue().matches("-?\\d+")) {
            n = new BigInteger(v.textValue());
        } else {
            throw bad(name, v);
        }
        if (n.compareTo(lo) < 0 || n.compareTo(hi) > 0) {
            throw bad(name, v);
        }
        return n;
    }

    /** An enum: members by name. */
    public static Codec<String> oneOf(List<String> members) {
        return new Fn<>(
                "enum(" + String.join("|", members) + ")",
                v -> {
                    if (!v.isTextual() || !members.contains(v.textValue())) {
                        throw bad("one of " + String.join(", ", members), v);
                    }
                    return v.textValue();
                },
                F::textNode);
    }

    /** The value of {@code name} in the {@code fields} object of a node, decoded; empty when absent or null. */
    public static <T> Optional<T> field(JsonNode fields, String name, Codec<T> c) {
        var v = fields == null ? null : fields.get(name);
        if (v == null || v.isNull()) {
            return Optional.empty();
        }
        try {
            return Optional.of(c.decode(v));
        } catch (WireException e) {
            throw new WireException(name + ": " + e.getMessage());
        }
    }

    /** As {@link #field}, for a field the read must show. */
    public static <T> T required(JsonNode fields, String name, Codec<T> c) {
        return field(fields, name, c).orElseThrow(() -> new WireException(name + ": missing from the answer"));
    }
}
