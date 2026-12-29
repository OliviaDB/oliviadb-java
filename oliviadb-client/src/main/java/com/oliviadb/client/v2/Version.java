// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A commit's read snapshot: an unsigned 64-bit value, opaque, with no default, read from the wire
 * losslessly. Canonical decimal text, strict equality, unsigned order ({@link
 * Long#compareUnsigned}). The bits are private: there is no public constructor taking a {@code
 * long}.
 *
 * {@snippet :
 * import com.oliviadb.client.v2.Version;
 * Version v1 = Version.parse("1");
 * Version v2 = Version.parse("2");
 * boolean newer = v2.compareTo(v1) > 0;
 * System.out.println(v2.toString() + " " + newer);
 * }
 */
public final class Version implements Comparable<Version> {
    private final long bits;

    private Version(long bits) {
        this.bits = bits;
    }

    /** Canonical unsigned decimal text: digits only, no leading zero (except {@code 0}), at most 2^64 - 1. */
    public static Version parse(String text) {
        if (text == null || !text.matches("0|[1-9][0-9]*")) {
            throw new WireException("version " + abbreviate(text) + " is not canonical unsigned decimal text");
        }
        if (text.length() > 20) {
            throw new WireException("version " + abbreviate(text) + " does not fit in 64 bits");
        }
        try {
            return new Version(Long.parseUnsignedLong(text));
        } catch (NumberFormatException e) {
            throw new WireException("version " + abbreviate(text) + " does not fit in 64 bits");
        }
    }

    /**
     * A version of a parsed JSON answer: text, or an integral number (Jackson keeps integers exact,
     * as {@code BigInteger} beyond a {@code long}). A floating-point number is refused: it may have
     * been rounded.
     */
    public static Version fromJson(JsonNode v) {
        if (v == null || v.isNull() || v.isMissingNode()) {
            throw new WireException("version is missing");
        }
        if (v.isTextual()) {
            return parse(v.textValue());
        }
        if (v.isIntegralNumber()) {
            var n = v.bigIntegerValue();
            if (n.signum() < 0 || n.bitLength() > 64) {
                throw new WireException("version " + n + " does not fit in 64 bits");
            }
            return new Version(n.longValue());
        }
        throw new WireException("version is neither a string nor an integer");
    }

    /** The version member {@code name} of a parsed object; a missing one is an error, never 0. */
    public static Version member(JsonNode obj, String name) {
        var v = obj.get(name);
        if (v == null || v.isNull()) {
            throw new WireException("version member \"" + name + "\" is missing");
        }
        return fromJson(v);
    }

    private static String abbreviate(String t) {
        return t == null ? "null" : "\"" + (t.length() > 32 ? t.substring(0, 32) : t) + "\"";
    }

    @Override
    public int compareTo(Version o) {
        return Long.compareUnsigned(bits, o.bits);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Version v && v.bits == bits;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(bits);
    }

    @Override
    public String toString() {
        return Long.toUnsignedString(bits);
    }
}
