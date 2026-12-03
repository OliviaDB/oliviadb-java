// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * Field encodings, from z/Architecture Principles of Operation (SA22-7832), chapter 8
 * "Decimal Instructions", "Decimal-Number Formats": packed decimal holds two digits per
 * byte (codes 0000-1001) and a sign in the rightmost four bits (1010, 1100, 1110, 1111
 * plus; 1011, 1101 minus; C and D preferred, F unsigned); zoned decimal holds one digit
 * per byte in the low four bits with the sign in the zone of the rightmost byte; binary
 * integers are big-endian two's complement (chapter 7, "Binary-Integer Representation").
 * Bytes that are no valid value raise {@link CodecException}, as the machine's data
 * exception would; a value that does not fit its field is refused, never cut.
 */
public final class Codecs {
    private Codecs() {}

    private static int sign(int nibble, String what) {
        return switch (nibble) {
            case 0xA, 0xC, 0xE, 0xF -> 1;
            case 0xB, 0xD -> -1;
            default ->
                throw new CodecException(
                        what + ": invalid sign X'" + Integer.toHexString(nibble).toUpperCase() + "'");
        };
    }

    private static int digit(int nibble, String what) {
        if (nibble > 9) {
            throw new CodecException(
                    what + ": invalid digit X'" + Integer.toHexString(nibble).toUpperCase() + "'");
        }
        return nibble;
    }

    private static String hex(byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = off; i < off + len; i++) {
            s.append(String.format("%02X", b[i] & 0xFF));
        }
        return s.toString();
    }

    public static BigDecimal decodePacked(byte[] b, int off, int len, int scale) {
        String what = "packed X'" + hex(b, off, len) + "'";
        BigInteger v = BigInteger.ZERO;
        for (int i = 0; i < len; i++) {
            int x = b[off + i] & 0xFF;
            v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(digit(x >> 4, what)));
            if (i < len - 1) {
                v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(digit(x & 0xF, what)));
            }
        }
        if (sign(b[off + len - 1] & 0xF, what) < 0) {
            v = v.negate();
        }
        return new BigDecimal(v, scale);
    }

    /** Unscaled digits of a value at a scale; refuses a value with more decimal places. */
    private static BigInteger unscaled(BigDecimal v, int scale, String what) {
        try {
            return v.setScale(scale).unscaledValue();
        } catch (ArithmeticException e) {
            throw new CodecException(what + ": " + v + " has more than " + scale + " decimal places");
        }
    }

    public static void encodePacked(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed) {
        String what = "packed(" + len + ")";
        BigInteger u = unscaled(v, scale, what);
        if (!signed && u.signum() < 0) {
            throw new CodecException(what + ": " + v + " is negative, the field is unsigned");
        }
        String digits = u.abs().toString();
        int room = 2 * len - 1;
        if (digits.length() > room) {
            throw new CodecException(what + ": " + v + " has more than " + room + " digits");
        }
        digits = "0".repeat(room - digits.length()) + digits;
        int sign = !signed ? 0xF : u.signum() < 0 ? 0xD : 0xC;
        for (int i = 0; i < len; i++) {
            int hi = digits.charAt(2 * i) - '0';
            int lo = i < len - 1 ? digits.charAt(2 * i + 1) - '0' : sign;
            b[off + i] = (byte) (hi << 4 | lo);
        }
    }

    public static BigDecimal decodeZoned(byte[] b, int off, int len, int scale) {
        String what = "zoned X'" + hex(b, off, len) + "'";
        BigInteger v = BigInteger.ZERO;
        for (int i = 0; i < len; i++) {
            int x = b[off + i] & 0xFF;
            // Zones other than the last byte's: the digit's zone (F in EBCDIC).
            if (i < len - 1 && x >> 4 != 0xF) {
                throw new CodecException(what + ": invalid zone in byte " + (i + 1));
            }
            v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(digit(x & 0xF, what)));
        }
        if (sign(b[off + len - 1] >> 4 & 0xF, what) < 0) {
            v = v.negate();
        }
        return new BigDecimal(v, scale);
    }

    public static void encodeZoned(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed) {
        String what = "zoned(" + len + ")";
        BigInteger u = unscaled(v, scale, what);
        if (!signed && u.signum() < 0) {
            throw new CodecException(what + ": " + v + " is negative, the field is unsigned");
        }
        String digits = u.abs().toString();
        if (digits.length() > len) {
            throw new CodecException(what + ": " + v + " has more than " + len + " digits");
        }
        digits = "0".repeat(len - digits.length()) + digits;
        for (int i = 0; i < len; i++) {
            b[off + i] = (byte) (0xF0 | (digits.charAt(i) - '0'));
        }
        int zone = !signed ? 0xF : u.signum() < 0 ? 0xD : 0xC;
        b[off + len - 1] = (byte) (zone << 4 | (b[off + len - 1] & 0xF));
    }

    public static BigDecimal decodeBinary(byte[] b, int off, int len, int scale, boolean signed) {
        byte[] x = Arrays.copyOfRange(b, off, off + len);
        BigInteger v = signed ? new BigInteger(x) : new BigInteger(1, x);
        return new BigDecimal(v, scale);
    }

    public static void encodeBinary(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed) {
        String what = "binary(" + len + ")";
        BigInteger u = unscaled(v, scale, what);
        if (!signed && u.signum() < 0) {
            throw new CodecException(what + ": " + v + " is negative, the field is unsigned");
        }
        int bits = signed ? 8 * len - 1 : 8 * len;
        if (u.bitLength() > bits) {
            throw new CodecException(what + ": " + v + " does not fit");
        }
        byte[] x = u.toByteArray();
        byte fill = (byte) (u.signum() < 0 ? 0xFF : 0);
        for (int i = 0; i < len; i++) {
            int j = x.length - len + i;
            b[off + i] = j >= 0 ? x[j] : fill;
        }
    }

    /** Characters; trailing blanks are not part of the value. */
    public static String decodeChar(byte[] b, int off, int len, Charset cs) {
        String s = new String(b, off, len, cs);
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == ' ') {
            e--;
        }
        return s.substring(0, e);
    }

    /** Characters padded with blanks; a longer value is refused. */
    public static void encodeChar(String v, byte[] b, int off, int len, Charset cs) {
        byte[] x = v.getBytes(cs);
        if (x.length > len) {
            throw new CodecException("char(" + len + "): \"" + v + "\" is " + x.length + " bytes");
        }
        byte blank = " ".getBytes(cs)[0];
        for (int i = 0; i < len; i++) {
            b[off + i] = i < x.length ? x[i] : blank;
        }
    }
}
