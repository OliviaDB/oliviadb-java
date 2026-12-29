// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.function.Function;

/**
 * The type of a field, as a value the compiler checks: {@code FieldType.decimal(18, 2)} instead of
 * the text {@code "decimal(18,2)"}. It carries the type descriptor the schema's layouts are written
 * in ({@link #text}) and the conversion of the network API's JSON value, so generated code names a
 * field's type once.
 *
 * @param <T> the Java type of a value (not a guarantee for masked fields, which are strings)
 */
public final class FieldType<T> {
    private final String text;
    private final Function<JsonNode, Object> conv;

    private FieldType(String text, Function<JsonNode, Object> conv) {
        this.text = text;
        this.conv = conv;
    }

    /** The type as type descriptors write it ({@code string(80)}, {@code decimal(18,2)}, ...). */
    public String text() {
        return text;
    }

    Function<JsonNode, Object> conv() {
        return conv;
    }

    /** What a masked field is read as: a string, whatever its type. */
    FieldType<String> masked() {
        return new FieldType<>(text, Values.STR);
    }

    /** Fixed-length or bounded UTF-8 string type ({@code string(length)}). */
    public static FieldType<String> string(int length) {
        return new FieldType<>("string(" + length + ")", Values.STR);
    }

    /** {@code string(n chars)}: at most {@code length} Unicode code points (spec schema.md 4.17). */
    public static FieldType<String> stringChars(int length) {
        return new FieldType<>("string(" + length + " chars)", Values.STR);
    }

    /** {@code string(n chars,collation)}. */
    public static FieldType<String> stringChars(int length, String collation) {
        return new FieldType<>("string(" + length + " chars," + collation + ")", Values.STR);
    }

    /** A string with the collation of an EBCDIC code page or another ({@code string(n,collation)}). */
    public static FieldType<String> string(int length, String collation) {
        return new FieldType<>("string(" + length + "," + collation + ")", Values.STR);
    }

    /** Variable-length UTF-8 text field type ({@code text}). */
    public static final FieldType<String> TEXT = new FieldType<>("text", Values.STR);

    /** Fixed-length byte-array field type ({@code bytes(length)}). */
    public static FieldType<byte[]> bytes(int length) {
        return new FieldType<>("bytes(" + length + ")", Values.BYTES);
    }

    /** A signed integer of 8, 16, 32 or 64 bits. */
    public static FieldType<?> intOf(int bits) {
        return integer(bits, true);
    }

    /** An unsigned integer of 8, 16, 32 or 64 bits. */
    public static FieldType<?> uintOf(int bits) {
        return integer(bits, false);
    }

    private static FieldType<?> integer(int bits, boolean signed) {
        if (bits != 8 && bits != 16 && bits != 32 && bits != 64) {
            throw new IllegalArgumentException("an integer has 8, 16, 32 or 64 bits, not " + bits);
        }
        String text = (signed ? "int" : "uint") + bits;
        boolean fitsInt = signed ? bits <= 32 : bits <= 16;
        boolean fitsLong = signed ? bits <= 64 : bits <= 32;
        return new FieldType<>(text, fitsInt ? Values.INT32 : fitsLong ? Values.INT64 : Values.UINT64);
    }

    /** Signed 32-bit integer field type ({@code int32}). */
    public static final FieldType<Integer> INT32 = new FieldType<>("int32", Values.INT32);
    /** Signed 64-bit integer field type ({@code int64}). */
    public static final FieldType<Long> INT64 = new FieldType<>("int64", Values.INT64);
    /** 64-bit IEEE-754 floating-point field type ({@code float64}). */
    public static final FieldType<Double> FLOAT64 = new FieldType<>("float64", Values.FLOAT64);
    /** Boolean field type ({@code bool}). */
    public static final FieldType<Boolean> BOOL = new FieldType<>("bool", Values.BOOL);
    /** Proleptic Gregorian calendar date field type ({@code date}). */
    public static final FieldType<LocalDate> DATE = new FieldType<>("date", Values.DATE);
    /**
     * UTC microsecond timestamp field type ({@code timestamp}). On writes, {@link Instant} values with
     * sub-microsecond nanoseconds are refused when encoded; truncate with
     * {@code instant.truncatedTo(ChronoUnit.MICROS)} before sending.
     */
    public static final FieldType<Instant> TIMESTAMP = new FieldType<>("timestamp", Values.TIMESTAMP);

    /** Exact base-10 decimal field type ({@code decimal(precision, scale)}). */
    public static FieldType<BigDecimal> decimal(int precision, int scale) {
        return new FieldType<>("decimal(" + precision + "," + scale + ")", Values.DECIMAL);
    }

    /**
     * A type given as its descriptor text, for a masked field (a read shows a string, so the
     * generated code has no class for its enum or reference).
     */
    public static FieldType<String> described(String text) {
        return new FieldType<>(text, Values.STR);
    }

    /** An enum of the generated code: its members' names and stored codes make the descriptor. */
    public static <E extends Enum<E> & Coded> FieldType<E> enumOf(Class<E> type) {
        E[] members = type.getEnumConstants();
        StringBuilder b = new StringBuilder("{\"enum\":[");
        for (int i = 0; i < members.length; i++) {
            b.append(i == 0 ? "" : ",")
                    .append("{\"name\":")
                    .append(quote(members[i].wire()))
                    .append(",\"value\":")
                    .append(quote(members[i].code()))
                    .append('}');
        }
        return new FieldType<>(b.append("]}").toString(), new EnumDecoder(Values.enumOf(members)));
    }

    /** Lets the model distinguish an unknown enum member from other invalid field values. */
    record EnumDecoder(Function<JsonNode, Object> decoder) implements Function<JsonNode, Object> {
        @Override
        public Object apply(JsonNode value) {
            return decoder.apply(value);
        }
    }

    /**
     * The members of a variant's discriminator, as {@code name, value} pairs: read as the name's
     * text (the cases of the variant make the model).
     */
    public static FieldType<String> members(String... namesAndValues) {
        if (namesAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("members are name, value pairs");
        }
        StringBuilder b = new StringBuilder("{\"enum\":[");
        for (int i = 0; i < namesAndValues.length; i += 2) {
            b.append(i == 0 ? "" : ",")
                    .append("{\"name\":")
                    .append(quote(namesAndValues[i]))
                    .append(",\"value\":")
                    .append(quote(namesAndValues[i + 1]))
                    .append('}');
        }
        return new FieldType<>(b.append("]}").toString(), Values.STR);
    }

    /**
     * A reference to a node of another type: {@code target} as the schema names it ({@code
     * Customer}, {@code ../Customer}), {@code onDelete} one of {@code restrict}, {@code cascade},
     * {@code keep}. Its value is a {@link Ref}.
     */
    public static <R> FieldType<Ref<R>> ref(String target, String onDelete) {
        return new FieldType<>("{\"on_delete\":" + quote(onDelete) + ",\"ref\":" + quote(target) + "}", Values.REF);
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static String quote(String s) {
        try {
            return MAPPER.writeValueAsString(s);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Override
    public String toString() {
        return text;
    }
}
