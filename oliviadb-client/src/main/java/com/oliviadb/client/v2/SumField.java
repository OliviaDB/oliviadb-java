// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.function.BinaryOperator;
import java.util.function.Function;

/**
 * An integer or decimal field: {@code V2Db.sum} and {@code V2Db.avg} take it.
 *
 * @param <R> the read type
 * @param <T> the field's type
 * @param <S> the type of its sum: {@code BigInteger} of an integer field, {@code BigDecimal} of a decimal one
 */
public final class SumField<R, T, S extends Number> extends OrderField<R, T> {
    private final Function<String, S> parse;
    private final BinaryOperator<S> plus;
    private final Function<S, BigDecimal> decimal;

    private SumField(
            String name,
            Codec<T> codec,
            Function<String, S> parse,
            BinaryOperator<S> plus,
            Function<S, BigDecimal> decimal) {
        super(name, codec);
        this.parse = parse;
        this.plus = plus;
        this.decimal = decimal;
    }

    /**
     * Used by generated code: an integer field.
     *
     * @param name the field's name
     * @param codec the field's codec
     * @param <R> the read type
     * @param <T> the field's type
     * @return the field
     */
    public static <R, T> SumField<R, T, BigInteger> integer(String name, Codec<T> codec) {
        return new SumField<>(name, codec, BigInteger::new, BigInteger::add, BigDecimal::new);
    }

    /**
     * Used by generated code: a decimal field.
     *
     * @param name the field's name
     * @param <R> the read type
     * @return the field
     */
    public static <R> SumField<R, BigDecimal, BigDecimal> decimal(String name) {
        return new SumField<>(name, Codecs.DECIMAL, Decimals::parse, Decimals::add, Function.identity());
    }

    /** A sum of the server's answer: text, and it may be wider than the field's type. */
    S total(com.fasterxml.jackson.databind.JsonNode v) {
        if (v.isTextual()) {
            try {
                return parse.apply(v.textValue());
            } catch (NumberFormatException e) {
                throw new WireException("sum of " + name() + ": " + v + " is not a sum");
            }
        }
        throw new WireException("sum of " + name() + ": " + v + " is not a sum");
    }

    S add(S a, S b) {
        return a == null ? b : plus.apply(a, b);
    }

    BigDecimal asDecimal(S s) {
        return decimal.apply(s);
    }
}
