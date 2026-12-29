// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.Text;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * Field encodings, from z/Architecture Principles of Operation (SA22-7832), chapter 8
 * "Decimal Instructions", "Decimal-Number Formats": packed decimal holds two digits per
 * byte (codes 0000-1001) and a sign in the rightmost four bits (1010, 1100, 1110, 1111
 * plus; 1011, 1101 minus; C and D preferred, F unsigned); zoned decimal holds one digit
 * per byte in the low four bits with the sign in the zone of the rightmost byte (of the first
 * byte with SIGN IS LEADING, Enterprise COBOL Language Reference, "SIGN clause"); binary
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

    /** Decodes a COMP-3 packed decimal field of {@code len} bytes at {@code off} with {@code scale} fractional digits; throws {@link CodecException} on invalid nibbles or sign. */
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

    /** Encodes {@code v} as COMP-3 packed decimal into {@code b[off..off+len)} at {@code scale}; throws {@link CodecException} on sign or digit overflow. */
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

    /** Zoned decimal in EBCDIC. Data of an ASCII runtime needs the overload that takes the {@link Runtime}. */
    public static BigDecimal decodeZoned(byte[] b, int off, int len, int scale) {
        return decodeZoned(b, off, len, scale, Runtime.EBCDIC);
    }

    /**
     * Zoned decimal as the runtime stores it: in EBCDIC the digits have zone F and the last byte
     * holds the sign; in ASCII (as GnuCOBOL stores it) the digits have zone 3 and a negative
     * number has zone 7 in the last byte. In ASCII the EBCDIC form is read too: releases up to
     * 0.6.6 of this library wrote it. The zone is read digit by digit, so a field that mixes the
     * two forms is read too.
     */
    public static BigDecimal decodeZoned(byte[] b, int off, int len, int scale, Runtime rt) {
        return decodeZoned(b, off, len, scale, rt, false);
    }

    /**
     * Zoned decimal whose sign is in the zone of the first byte when {@code signLeading} (SIGN IS LEADING without
     * SEPARATE), else of the last.
     */
    public static BigDecimal decodeZoned(byte[] b, int off, int len, int scale, Runtime rt, boolean signLeading) {
        int at = signLeading ? 0 : len - 1;
        boolean ascii = rt != Runtime.EBCDIC;
        String what = "zoned X'" + hex(b, off, len) + "'";
        BigInteger v = BigInteger.ZERO;
        for (int i = 0; i < len; i++) {
            int x = b[off + i] & 0xFF;
            // Zones other than the sign's: the digit's zone.
            if (i != at && x >> 4 != 0xF && !(ascii && x >> 4 == 0x3)) {
                boolean sign = x >> 4 == 0xC || x >> 4 == 0xD || (ascii && x >> 4 == 0x7);
                throw new CodecException(what + ": invalid zone in byte " + (i + 1)
                        + (i == 0 && sign
                                ? ": a sign in the first byte, a SIGN IS LEADING field needs signLeading = true (generate"
                                        + " the mapping code again)"
                                : ""));
            }
            v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(digit(x & 0xF, what)));
        }
        int last = b[off + at] >> 4 & 0xF;
        boolean negative = ascii && last == 0x7;
        if (!negative && !(ascii && last == 0x3)) {
            negative = sign(last, what) < 0;
        }
        if (negative) {
            v = v.negate();
        }
        return new BigDecimal(v, scale);
    }

    /**
     * Zoned decimal as {@link #decodeZoned(byte[], int, int, int, Runtime, boolean)} reads it, or, when
     * {@code signSeparate} (SIGN ... SEPARATE), digits and a {@code +} or {@code -} of its own.
     */
    public static BigDecimal decodeZoned(
            byte[] b, int off, int len, int scale, Runtime rt, boolean signLeading, boolean signSeparate) {
        if (!signSeparate) {
            return decodeZoned(b, off, len, scale, rt, signLeading);
        }
        boolean ascii = rt != Runtime.EBCDIC;
        String what = "zoned X'" + hex(b, off, len) + "'";
        int sign = b[off + (signLeading ? 0 : len - 1)] & 0xFF;
        boolean negative = sign == (ascii ? '-' : 0x60);
        if (!negative && sign != (ascii ? '+' : 0x4E)) {
            throw new CodecException(what + ": no + or - where the separate sign is");
        }
        BigInteger v = BigInteger.ZERO;
        int first = off + (signLeading ? 1 : 0);
        for (int i = first; i < first + len - 1; i++) {
            int x = b[i] & 0xFF;
            if (x >> 4 != (ascii ? 0x3 : 0xF)) {
                throw new CodecException(what + ": invalid zone in byte " + (i - off + 1));
            }
            v = v.multiply(BigInteger.TEN).add(BigInteger.valueOf(digit(x & 0xF, what)));
        }
        return new BigDecimal(negative ? v.negate() : v, scale);
    }

    /** Zoned decimal as {@link #decodeZoned(byte[], int, int, int, Runtime, boolean, boolean)} reads it. */
    public static void encodeZoned(
            BigDecimal v,
            byte[] b,
            int off,
            int len,
            int scale,
            boolean signed,
            Runtime rt,
            boolean signLeading,
            boolean signSeparate) {
        if (!signSeparate) {
            encodeZoned(v, b, off, len, scale, signed, rt, signLeading);
            return;
        }
        boolean ascii = rt != Runtime.EBCDIC;
        String what = "zoned(" + len + ")";
        BigInteger u = unscaled(v, scale, what);
        String digits = u.abs().toString();
        if (digits.length() > len - 1) {
            throw new CodecException(what + ": " + v + " has more than " + (len - 1) + " digits");
        }
        digits = "0".repeat(len - 1 - digits.length()) + digits;
        int first = off + (signLeading ? 1 : 0);
        for (int i = 0; i < len - 1; i++) {
            b[first + i] = (byte) ((ascii ? 0x30 : 0xF0) | (digits.charAt(i) - '0'));
        }
        int sign = u.signum() < 0 ? (ascii ? '-' : 0x60) : (ascii ? '+' : 0x4E);
        b[off + (signLeading ? 0 : len - 1)] = (byte) sign;
    }

    /** Zoned decimal in EBCDIC. Data of an ASCII runtime needs the overload that takes the {@link Runtime}. */
    public static void encodeZoned(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed) {
        encodeZoned(v, b, off, len, scale, signed, Runtime.EBCDIC);
    }

    /** Zoned decimal as the runtime stores it ({@link #decodeZoned}). */
    public static void encodeZoned(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed, Runtime rt) {
        encodeZoned(v, b, off, len, scale, signed, rt, false);
    }

    /** Zoned decimal with the sign where {@link #decodeZoned(byte[], int, int, int, Runtime, boolean)} reads it. */
    public static void encodeZoned(
            BigDecimal v, byte[] b, int off, int len, int scale, boolean signed, Runtime rt, boolean signLeading) {
        boolean ascii = rt != Runtime.EBCDIC;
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
            b[off + i] = (byte) ((ascii ? 0x30 : 0xF0) | (digits.charAt(i) - '0'));
        }
        int zone = !signed ? 0xF : u.signum() < 0 ? 0xD : 0xC;
        if (ascii) {
            zone = u.signum() < 0 ? 0x7 : 0x3;
        }
        int at = off + (signLeading ? 0 : len - 1);
        b[at] = (byte) (zone << 4 | (b[at] & 0xF));
    }

    /** A big-endian binary number. Data of {@link Runtime#ASCII_LE} needs the overload that takes the runtime. */
    public static BigDecimal decodeBinary(byte[] b, int off, int len, int scale, boolean signed) {
        return decodeBinary(b, off, len, scale, signed, Runtime.EBCDIC);
    }

    /** A binary number in the runtime's byte order (little-endian in {@link Runtime#ASCII_LE}). */
    public static BigDecimal decodeBinary(byte[] b, int off, int len, int scale, boolean signed, Runtime rt) {
        byte[] x = Arrays.copyOfRange(b, off, off + len);
        if (!rt.bigEndian) {
            reverse(x, 0, len);
        }
        BigInteger v = signed ? new BigInteger(x) : new BigInteger(1, x);
        return new BigDecimal(v, scale);
    }

    /**
     * A binary number; with {@code nativeOrder} (COMP-5) in the machine's byte order: little-endian in every ASCII
     * runtime, whatever the runtime says for COMP.
     */
    public static BigDecimal decodeBinary(
            byte[] b, int off, int len, int scale, boolean signed, Runtime rt, boolean nativeOrder) {
        return decodeBinary(b, off, len, scale, signed, order(rt, nativeOrder));
    }

    /** A binary number as {@link #decodeBinary(byte[], int, int, int, boolean, Runtime, boolean)} reads it. */
    public static void encodeBinary(
            BigDecimal v, byte[] b, int off, int len, int scale, boolean signed, Runtime rt, boolean nativeOrder) {
        encodeBinary(v, b, off, len, scale, signed, order(rt, nativeOrder));
    }

    private static Runtime order(Runtime rt, boolean nativeOrder) {
        return nativeOrder && rt != Runtime.EBCDIC ? Runtime.ASCII_LE : rt;
    }

    /** A big-endian binary number. Data of {@link Runtime#ASCII_LE} needs the overload that takes the runtime. */
    public static void encodeBinary(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed) {
        encodeBinary(v, b, off, len, scale, signed, Runtime.EBCDIC);
    }

    /** A binary number in the runtime's byte order. */
    public static void encodeBinary(BigDecimal v, byte[] b, int off, int len, int scale, boolean signed, Runtime rt) {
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
        if (!rt.bigEndian) {
            reverse(b, off, len);
        }
    }

    private static void reverse(byte[] b, int off, int len) {
        for (int i = off, j = off + len - 1; i < j; i++, j--) {
            byte t = b[i];
            b[i] = b[j];
            b[j] = t;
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

    /** Characters padded with blanks; a longer value or a character the code page cannot hold is refused. */
    public static void encodeChar(String v, byte[] b, int off, int len, Charset cs) {
        byte[] x;
        try {
            x = Text.encode(v, cs);
        } catch (IllegalArgumentException e) {
            throw new CodecException("char(" + len + "): " + e.getMessage());
        }
        if (x.length > len) {
            throw new CodecException("char(" + len + "): \"" + v + "\" is " + x.length + " bytes");
        }
        byte blank = " ".getBytes(cs)[0];
        for (int i = 0; i < len; i++) {
            b[off + i] = i < x.length ? x[i] : blank;
        }
    }
}
