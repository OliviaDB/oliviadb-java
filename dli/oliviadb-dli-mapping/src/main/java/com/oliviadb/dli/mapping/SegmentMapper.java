// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.Path;
import com.oliviadb.dli.Pcb;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.SsaList;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads and writes one {@link Segment} record type: each component's bytes at its
 * {@link Field} place, in the program's character set. Built once per type and runtime
 * ({@link #of}).
 */
public final class SegmentMapper<T extends Record> {
    private record Comp(
            String name,
            String field,
            int offset,
            int length,
            FieldType type,
            int scale,
            boolean signed,
            boolean signLeading,
            boolean signSeparate,
            boolean nativeOrder,
            Class<?> jtype,
            When when,
            Key key) {}

    private static final Map<String, SegmentMapper<?>> CACHE = new ConcurrentHashMap<>();

    private final Class<T> type;
    private final Runtime rt;
    private final Charset cs;
    private final String segment;
    private final int length;
    private final List<Comp> comps = new ArrayList<>();
    private final Constructor<T> ctor;

    /** Returns a cached {@link SegmentMapper} for the {@code @Segment}-annotated record {@code type} and {@code rt}. */
    @SuppressWarnings("unchecked")
    public static <T extends Record> SegmentMapper<T> of(Class<T> type, Runtime rt) {
        return (SegmentMapper<T>) CACHE.computeIfAbsent(type.getName() + "/" + rt, k -> new SegmentMapper<>(type, rt));
    }

    private SegmentMapper(Class<T> type, Runtime rt) {
        Segment s = type.getAnnotation(Segment.class);
        if (s == null) {
            throw new IllegalArgumentException(type.getName() + " has no @Segment");
        }
        this.type = type;
        this.rt = rt;
        this.cs = rt.charset;
        this.segment = s.name();
        RecordComponent[] rc = type.getRecordComponents();
        Class<?>[] types = new Class<?>[rc.length];
        int end = 0;
        for (int i = 0; i < rc.length; i++) {
            RecordComponent c = rc[i];
            types[i] = c.getType();
            Field f = c.getAnnotation(Field.class);
            if (f == null) {
                throw new IllegalArgumentException(type.getName() + "." + c.getName() + " has no @Field");
            }
            check(type, c, f);
            comps.add(new Comp(
                    c.getName(),
                    f.name().isEmpty() ? c.getName() : f.name(),
                    f.offset(),
                    f.length(),
                    f.type(),
                    f.scale(),
                    f.signed(),
                    f.signLeading(),
                    f.signSeparate(),
                    f.nativeOrder(),
                    c.getType(),
                    c.getAnnotation(When.class),
                    c.getAnnotation(Key.class)));
            end = Math.max(end, f.offset() + f.length());
        }
        this.length = s.length() > 0 ? s.length() : end;
        if (end > length) {
            throw new IllegalArgumentException(
                    type.getName() + ": fields end at " + end + ", the segment has " + length + " bytes");
        }
        for (Comp c : comps) {
            if (c.when != null && comps.stream().noneMatch(d -> d.field.equals(c.when.field()))) {
                throw new IllegalArgumentException(
                        type.getName() + "." + c.name + ": @When names no field " + c.when.field());
            }
        }
        try {
            this.ctor = type.getDeclaredConstructor(types);
            this.ctor.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(type.getName() + ": no canonical constructor", e);
        }
    }

    private static void check(Class<?> t, RecordComponent c, Field f) {
        Class<?> j = c.getType();
        boolean ok = switch (f.type()) {
            case CHAR -> j == String.class || j == byte[].class;
            case HEX -> j == byte[].class;
            case PACKED, ZONED, BINARY ->
                j == BigDecimal.class
                        || j == long.class
                        || j == int.class
                        || j == short.class
                        || j == Long.class
                        || j == Integer.class
                        || j == Short.class
                        || j == byte[].class;
        };
        if (!ok) {
            throw new IllegalArgumentException(
                    t.getName() + "." + c.getName() + ": " + f.type() + " cannot be a " + j.getSimpleName());
        }
        if (f.scale() != 0
                && (j == long.class
                        || j == int.class
                        || j == short.class
                        || j == Long.class
                        || j == Integer.class
                        || j == Short.class)) {
            throw new IllegalArgumentException(
                    t.getName() + "." + c.getName() + ": a field with decimal places needs BigDecimal");
        }
        if (f.length() <= 0 || f.offset() < 0) {
            throw new IllegalArgumentException(t.getName() + "." + c.getName() + ": bad offset or length");
        }
    }

    /** Returns the DBD segment name mapped by this mapper. */
    public String segment() {
        return segment;
    }

    /** Returns the fixed segment buffer length in bytes. */
    public int length() {
        return length;
    }

    /** Returns the mapped Java record class. */
    public Class<T> type() {
        return type;
    }

    /** The parent segment's record type (from {@link Segment#parent()}), or null for a root. */
    public Class<?> parentType() {
        Class<?> p = type.getAnnotation(Segment.class).parent();
        return p == Void.class ? null : p;
    }

    /** A key value as the key field's bytes (for a qualified SSA). */
    public byte[] keyBytes(Object key) {
        Comp c = comps.stream()
                .filter(x -> x.key != null)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(type.getName() + " has no @Key"));
        byte[] b = new byte[c.offset + c.length];
        encode(c, key, b);
        return Arrays.copyOfRange(b, c.offset, c.offset + c.length);
    }

    /** The key of a record. */
    public Object keyOf(T r) {
        RecordComponent[] rc = type.getRecordComponents();
        for (int i = 0; i < rc.length; i++) {
            if (comps.get(i).key != null) {
                try {
                    return rc[i].getAccessor().invoke(r);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        throw new IllegalStateException(type.getName() + " has no @Key");
    }

    /** The key field's DBD name (for qualified SSAs), or null. */
    public String keyField() {
        return comps.stream()
                .filter(c -> c.key != null)
                .map(c -> c.key.value().isEmpty() ? c.field : c.key.value())
                .findFirst()
                .orElse(null);
    }

    private Object decode(Comp c, byte[] b, int base) {
        int off = base + c.offset;
        if (c.jtype == byte[].class) {
            return Arrays.copyOfRange(b, off, off + c.length);
        }
        return switch (c.type) {
            case CHAR -> Codecs.decodeChar(b, off, c.length, cs);
            case HEX -> Arrays.copyOfRange(b, off, off + c.length);
            case PACKED -> number(c, Codecs.decodePacked(b, off, c.length, c.scale));
            case ZONED -> number(c, Codecs.decodeZoned(b, off, c.length, c.scale, rt, c.signLeading, c.signSeparate));
            case BINARY -> number(c, Codecs.decodeBinary(b, off, c.length, c.scale, c.signed, rt, c.nativeOrder));
        };
    }

    private static Object number(Comp c, BigDecimal v) {
        try {
            if (c.jtype == long.class || c.jtype == Long.class) {
                return v.longValueExact();
            }
            if (c.jtype == int.class || c.jtype == Integer.class) {
                return v.intValueExact();
            }
            if (c.jtype == short.class || c.jtype == Short.class) {
                return v.shortValueExact();
            }
        } catch (ArithmeticException e) {
            throw new CodecException(c.name + ": " + v + " does not fit a " + c.jtype.getSimpleName());
        }
        return v;
    }

    private boolean applies(Comp c, byte[] b, int base) {
        if (c.when == null) {
            return true;
        }
        Comp d = comps.stream()
                .filter(x -> x.field.equals(c.when.field()))
                .findFirst()
                .orElseThrow();
        String v = String.valueOf(decode(d, b, base));
        return Arrays.asList(c.when.values()).contains(v);
    }

    /** The record from segment bytes starting at {@code base}. */
    public T read(byte[] b, int base) {
        Object[] args = new Object[comps.size()];
        for (int i = 0; i < args.length; i++) {
            Comp c = comps.get(i);
            if (!applies(c, b, base)) {
                if (c.jtype.isPrimitive()) {
                    throw new IllegalArgumentException(
                            type.getName() + "." + c.name + ": a variant field must be a reference type");
                }
                continue;
            }
            try {
                args[i] = decode(c, b, base);
            } catch (CodecException e) {
                throw new CodecException(segment + "." + c.field + ": " + e.getMessage());
            }
        }
        try {
            return ctor.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Decodes a record from offset 0 of {@code b}; throws {@link CodecException} on invalid field bytes. */
    public T read(byte[] b) {
        return read(b, 0);
    }

    /** The record from a get call's result (the segment at the start of the I/O area). */
    public T read(Path p) {
        if (!p.segment().equals(segment)) {
            throw new IllegalArgumentException("the call returned " + p.segment() + ", not " + segment);
        }
        return read(p.bytes(), 0);
    }

    /**
     * Segment bytes for a record: unset bytes (gaps, FILLER, variants not selected) are
     * blanks, or taken from {@code base} when given (the segment as it was read: a REPL
     * keeps what the record does not map).
     */
    public byte[] write(T r, byte[] base) {
        byte[] b = new byte[length];
        if (base != null) {
            System.arraycopy(base, 0, b, 0, Math.min(base.length, length));
        } else {
            Arrays.fill(b, " ".getBytes(cs)[0]);
        }
        Object[] vals = new Object[comps.size()];
        for (int i = 0; i < comps.size(); i++) {
            try {
                vals[i] = type.getRecordComponents()[i].getAccessor().invoke(r);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        // Discriminators and plain fields first, then the variants they select.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < comps.size(); i++) {
                Comp c = comps.get(i);
                if ((c.when != null) != (pass == 1) || vals[i] == null) {
                    continue;
                }
                if (c.when != null && !applies(c, b, 0)) {
                    throw new CodecException(
                            segment + "." + c.field + " is set, but " + c.when.field() + " selects another variant");
                }
                encode(c, vals[i], b);
            }
        }
        return b;
    }

    /** Encodes record {@code r} into a fresh blank-padded segment buffer. */
    public byte[] write(T r) {
        return write(r, null);
    }

    private void encode(Comp c, Object v, byte[] b) {
        try {
            if (v instanceof byte[] x) {
                if (x.length != c.length) {
                    throw new CodecException(c.field + ": " + x.length + " bytes for a field of " + c.length);
                }
                System.arraycopy(x, 0, b, c.offset, c.length);
                return;
            }
            switch (c.type) {
                case CHAR -> Codecs.encodeChar((String) v, b, c.offset, c.length, cs);
                case HEX -> throw new CodecException(c.field + ": HEX needs byte[]");
                case PACKED -> Codecs.encodePacked(decimal(v), b, c.offset, c.length, c.scale, c.signed);
                case ZONED ->
                    Codecs.encodeZoned(
                            decimal(v), b, c.offset, c.length, c.scale, c.signed, rt, c.signLeading, c.signSeparate);
                case BINARY ->
                    Codecs.encodeBinary(decimal(v), b, c.offset, c.length, c.scale, c.signed, rt, c.nativeOrder);
                default -> throw new CodecException(c.field + ": field type " + c.type + " not handled");
            }
        } catch (CodecException e) {
            throw new CodecException(segment + "." + c.field + ": " + e.getMessage());
        }
    }

    private static BigDecimal decimal(Object v) {
        return v instanceof BigDecimal d ? d : BigDecimal.valueOf(((Number) v).longValue());
    }

    // Typed calls.

    /** Executes {@code GU} on {@code pcb} with {@code ssas} and decodes the returned segment. */
    public T getUnique(Pcb pcb, SsaList ssas) {
        return read(pcb.getUnique(ssas));
    }

    /** Executes {@code GN} on {@code pcb} with {@code ssas} and decodes the returned segment. */
    public T getNext(Pcb pcb, SsaList ssas) {
        return read(pcb.getNext(ssas));
    }

    /** Executes {@code GHU} on {@code pcb} with {@code ssas} and decodes the returned segment. */
    public T getHoldUnique(Pcb pcb, SsaList ssas) {
        return read(pcb.getHoldUnique(ssas));
    }

    /** ISRT of the record under the parents the SSAs give (the last SSA is added: this segment). */
    public void insert(Pcb pcb, T r, SsaList parents) {
        pcb.insert(write(r), (parents == null ? SsaList.of(segment) : parents.ssa(segment)));
    }

    /** REPL of the segment the last get hold returned, keeping bytes the record does not map. */
    public void replace(Pcb pcb, T r, byte[] asRead) {
        pcb.replace(write(r, asRead));
    }

    /** A raw status without exceptions, for callers that check it themselves. */
    public DliStatus status(Pcb pcb) {
        return pcb.status();
    }
}
