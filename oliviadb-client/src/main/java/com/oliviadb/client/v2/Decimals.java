// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Exact decimals on {@link BigDecimal}: at most 63 digits, scale preserved on a round trip,
 * compared with {@link #eq} (never {@code equals}: {@code 1.0} and {@code 1.00} are the same value).
 *
 * {@snippet :
 * import com.oliviadb.client.v2.Decimals;
 * import java.math.BigDecimal;
 * BigDecimal total = Decimals.add(Decimals.parse("12.50"), Decimals.parse("0.25"));
 * System.out.println(total.toPlainString());
 * }
 */
public final class Decimals {
    /** The widest {@code decimal(p, s)} of the schema language. */
    public static final int MAX_DIGITS = 63;

    private Decimals() {}

    private static BigDecimal checked(BigDecimal d) {
        if (d.scale() > MAX_DIGITS || d.scale() < 0 || d.precision() > MAX_DIGITS) {
            throw new WireException("a decimal has at most " + MAX_DIGITS + " digits");
        }
        return d;
    }

    /** {@code [-]digits[.digits]}; the length is checked first. {@code -0.00} is zero. */
    public static BigDecimal parse(String text) {
        if (text == null || text.length() > 2 * MAX_DIGITS + 4) {
            throw new WireException("not a decimal number (or more than " + MAX_DIGITS + " digits)");
        }
        if (!text.matches("-?[0-9]+(\\.[0-9]+)?")) {
            throw new WireException(
                    "\"" + (text.length() > 80 ? text.substring(0, 80) : text) + "\" is not a decimal number");
        }
        var d = new BigDecimal(text);
        return checked(d.signum() == 0 ? d.abs() : d);
    }

    /** Adds two exact decimals, throwing {@link WireException} if the result exceeds {@link #MAX_DIGITS}. */
    public static BigDecimal add(BigDecimal a, BigDecimal b) {
        return checked(a.add(b, MathContext.UNLIMITED));
    }

    /** Subtracts {@code b} from {@code a}, throwing {@link WireException} if the result exceeds {@link #MAX_DIGITS}. */
    public static BigDecimal sub(BigDecimal a, BigDecimal b) {
        return checked(a.subtract(b, MathContext.UNLIMITED));
    }

    /** Multiplies two exact decimals, throwing {@link WireException} if the result exceeds {@link #MAX_DIGITS}. */
    public static BigDecimal mul(BigDecimal a, BigDecimal b) {
        return checked(a.multiply(b, MathContext.UNLIMITED));
    }

    /** Numeric equality: {@code 1.0} and {@code 1.00} are equal. */
    public static boolean eq(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) == 0;
    }

    /** The same value at {@code scale}. Raising it is exact; lowering it needs a mode ({@code null}: exact, refuses to drop a digit). */
    public static BigDecimal rescale(BigDecimal a, int scale, RoundingMode mode) {
        try {
            return checked(a.setScale(scale, mode == null ? RoundingMode.UNNECESSARY : mode));
        } catch (ArithmeticException e) {
            throw new WireException(
                    "rescaling " + a.toPlainString() + " to " + scale + " places would drop a non-zero digit");
        }
    }

    /** A string equal for equal values whatever the scale ({@code 1.0} and {@code 1.00}): the key of a map. */
    public static String hashKey(BigDecimal a) {
        return a.signum() == 0 ? "0" : a.stripTrailingZeros().toString();
    }
}
