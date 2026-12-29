// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Segment search arguments, built from segment names, command codes and qualifications
 * (field, operator, value), in the program's character set. Values given as text are
 * encoded in it; values given as bytes are used as they are (packed, binary keys).
 *
 * {@snippet :
 * import com.oliviadb.dli.Runtime;
 * import com.oliviadb.dli.SsaList;
 * byte[][] ssas = SsaList.of("PART")
 *         .commands("D")
 *         .qualify("PARTNO", SsaList.Op.EQ, "P001")
 *         .bytes(Runtime.ASCII_BE);
 * System.out.println(ssas.length);
 * }
 */
public final class SsaList {
    /**
     * Relational operators, 2 bytes each (IMS 15.5 Application Programming, "SSA coding rules",
     * Table 38, page 222). Not equal is written alphabetically, NE: the symbolic form needs the
     * not sign, which has no ASCII character.
     */
    public enum Op {
        /** Equal ({@code = }). */
        EQ("= "),
        /** Not equal ({@code NE}). */
        NE("NE"),
        /** Greater than ({@code > }). */
        GT("> "),
        /** Greater than or equal ({@code >=}). */
        GE(">="),
        /** Less than ({@code < }). */
        LT("< "),
        /** Less than or equal ({@code <=}). */
        LE("<=");
        final String text;

        Op(String t) {
            text = t;
        }
    }

    private record Term(String field, Op op, Object value, String connector) {}

    private static final class Seg {
        final String name;
        String commands = "";
        final List<Term> terms = new ArrayList<>();

        Seg(String n) {
            name = n;
        }
    }

    private final List<Seg> segs = new ArrayList<>();

    private SsaList() {}

    /** Returns an empty SSA list for unqualified calls. */
    public static SsaList none() {
        return new SsaList();
    }

    /** Start with an unqualified SSA for a segment type. */
    public static SsaList of(String segment) {
        return new SsaList().ssa(segment);
    }

    /** Add an SSA for the next level (or a level further down). */
    public SsaList ssa(String segment) {
        segs.add(new Seg(segment));
        return this;
    }

    /** Command codes of the last SSA (e.g. "D", "P", "L"). */
    public SsaList commands(String codes) {
        last().commands = codes;
        return this;
    }

    /** Adds a text-encoded qualification term on {@code field} to the last SSA. */
    public SsaList qualify(String field, Op op, String value) {
        return term(field, op, value, null);
    }

    /** Adds a raw-byte qualification term on {@code field} to the last SSA. */
    public SsaList qualify(String field, Op op, byte[] value) {
        return term(field, op, value, null);
    }

    /** Appends an AND ({@code &}) text-encoded qualification term to the last SSA. */
    public SsaList and(String field, Op op, String value) {
        return term(field, op, value, "&");
    }

    /** Appends an AND ({@code &}) raw-byte qualification term to the last SSA. */
    public SsaList and(String field, Op op, byte[] value) {
        return term(field, op, value, "&");
    }

    /** Appends an OR ({@code |}) text-encoded qualification term to the last SSA. */
    public SsaList or(String field, Op op, String value) {
        return term(field, op, value, "|");
    }

    private SsaList term(String field, Op op, Object v, String conn) {
        Seg s = last();
        if (s.terms.isEmpty() && conn != null) {
            throw new IllegalArgumentException("the first qualification has no connector");
        }
        s.terms.add(new Term(field, op, v, s.terms.isEmpty() ? null : conn == null ? "&" : conn));
        return this;
    }

    private Seg last() {
        if (segs.isEmpty()) {
            throw new IllegalStateException("no SSA yet");
        }
        return segs.get(segs.size() - 1);
    }

    private static byte[] value(String segment, String field, String value, Runtime rt) {
        try {
            return Text.encode(value, rt.charset);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(segment + "." + field + ": " + e.getMessage(), e);
        }
    }

    /** The SSAs as the program passes them. */
    public byte[][] bytes(Runtime rt) {
        byte[][] out = new byte[segs.size()][];
        for (int i = 0; i < segs.size(); i++) {
            Seg s = segs.get(i);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            String head = String.format("%-8s", s.name)
                    + (s.commands.isEmpty() ? (s.terms.isEmpty() ? " " : "") : "*" + s.commands);
            b.writeBytes(head.getBytes(rt.charset));
            if (!s.terms.isEmpty()) {
                b.writeBytes("(".getBytes(rt.charset));
                for (Term t : s.terms) {
                    if (t.connector() != null) {
                        b.writeBytes(t.connector().getBytes(rt.charset));
                    }
                    b.writeBytes((String.format("%-8s", t.field()) + t.op().text).getBytes(rt.charset));
                    b.writeBytes(t.value() instanceof byte[] v ? v : value(s.name, t.field(), (String) t.value(), rt));
                }
                b.writeBytes(")".getBytes(rt.charset));
            } else if (!s.commands.isEmpty()) {
                b.writeBytes(" ".getBytes(rt.charset));
            }
            out[i] = b.toByteArray();
        }
        return out;
    }
}
