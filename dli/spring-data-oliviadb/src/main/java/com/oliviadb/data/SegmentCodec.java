// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.mapping.OliviaDbPersistentProperty;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.mapping.CodecException;
import com.oliviadb.dli.mapping.Codecs;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.When;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.mapping.Parameter;
import org.springframework.data.mapping.PersistentPropertyAccessor;
import org.springframework.data.mapping.model.EntityInstantiators;
import org.springframework.data.mapping.model.ParameterValueProvider;

/**
 * Segment bytes to objects and back, by the {@code @Field}s of a segment type: CHAR in the
 * program's character set, PACKED, ZONED and BINARY numbers ({@link Codecs}), HEX bytes.
 * Variant fields ({@code @When}) are read only when their discriminator selects them.
 */
final class SegmentCodec {
    private final Runtime rt;
    private final Charset cs;
    private final EntityInstantiators instantiators = new EntityInstantiators();

    SegmentCodec(Runtime rt) {
        this.rt = rt;
        this.cs = rt.charset;
    }

    Runtime runtime() {
        return rt;
    }

    static void check(OliviaDbPersistentEntity<?> e) {
        for (OliviaDbPersistentProperty p : e.fields()) {
            Class<?> j = p.getType();
            Field f = p.field();
            boolean integral = j == long.class
                    || j == int.class
                    || j == short.class
                    || j == Long.class
                    || j == Integer.class
                    || j == Short.class;
            boolean ok = switch (f.type()) {
                case CHAR -> j == String.class || j == byte[].class;
                case HEX -> j == byte[].class;
                case PACKED, ZONED, BINARY -> j == BigDecimal.class || integral || j == byte[].class;
            };
            if (!ok) {
                throw new MappingException(e.getType().getName() + "." + p.getName() + ": " + f.type() + " cannot be a "
                        + j.getSimpleName());
            }
            if (f.scale() != 0 && integral) {
                throw new MappingException(
                        e.getType().getName() + "." + p.getName() + ": a field with decimal places needs BigDecimal");
            }
            if (p.when() != null && j.isPrimitive()) {
                throw new MappingException(
                        e.getType().getName() + "." + p.getName() + ": a variant field must be a reference type");
            }
        }
    }

    Object decode(OliviaDbPersistentProperty p, byte[] b, int off) {
        Field f = p.field();
        Class<?> j = p.getType();
        try {
            if (j == byte[].class) {
                return Arrays.copyOfRange(b, off, off + f.length());
            }
            return switch (f.type()) {
                case CHAR -> Codecs.decodeChar(b, off, f.length(), cs);
                case HEX -> Arrays.copyOfRange(b, off, off + f.length());
                case PACKED -> number(p, Codecs.decodePacked(b, off, f.length(), f.scale()));
                case ZONED ->
                    number(p, Codecs.decodeZoned(b, off, f.length(), f.scale(), rt, f.signLeading(), f.signSeparate()));
                case BINARY ->
                    number(p, Codecs.decodeBinary(b, off, f.length(), f.scale(), f.signed(), rt, f.nativeOrder()));
            };
        } catch (CodecException e) {
            throw new CodecException(
                    p.getOwner().getType().getSimpleName() + "." + p.fieldName() + ": " + e.getMessage());
        }
    }

    private static Object number(OliviaDbPersistentProperty p, BigDecimal v) {
        Class<?> j = p.getType();
        try {
            if (j == long.class || j == Long.class) {
                return v.longValueExact();
            }
            if (j == int.class || j == Integer.class) {
                return v.intValueExact();
            }
            if (j == short.class || j == Short.class) {
                return v.shortValueExact();
            }
        } catch (ArithmeticException e) {
            throw new CodecException(p.getName() + ": " + v + " does not fit a " + j.getSimpleName());
        }
        return v;
    }

    /** The field's bytes for a value (a qualification value). */
    byte[] encodeValue(OliviaDbPersistentProperty p, Object v) {
        Field f = p.field();
        byte[] b = new byte[f.offset() + f.length()];
        encode(p, v, b, 0);
        return Arrays.copyOfRange(b, 0, f.length());
    }

    private void encode(OliviaDbPersistentProperty p, Object v, byte[] b, int off) {
        Field f = p.field();
        try {
            if (v instanceof byte[] x) {
                if (x.length != f.length()) {
                    throw new CodecException(x.length + " bytes for a field of " + f.length());
                }
                System.arraycopy(x, 0, b, off, f.length());
                return;
            }
            switch (f.type()) {
                case CHAR -> Codecs.encodeChar((String) v, b, off, f.length(), cs);
                case HEX -> throw new CodecException("HEX needs byte[]");
                case PACKED -> Codecs.encodePacked(decimal(v), b, off, f.length(), f.scale(), f.signed());
                case ZONED ->
                    Codecs.encodeZoned(
                            decimal(v),
                            b,
                            off,
                            f.length(),
                            f.scale(),
                            f.signed(),
                            rt,
                            f.signLeading(),
                            f.signSeparate());
                case BINARY ->
                    Codecs.encodeBinary(decimal(v), b, off, f.length(), f.scale(), f.signed(), rt, f.nativeOrder());
                default -> throw new CodecException("field type " + f.type() + " not handled");
            }
        } catch (CodecException | ClassCastException e) {
            throw new CodecException(
                    p.getOwner().getType().getSimpleName() + "." + p.fieldName() + ": " + e.getMessage());
        }
    }

    private static BigDecimal decimal(Object v) {
        return v instanceof BigDecimal d ? d : BigDecimal.valueOf(((Number) v).longValue());
    }

    private boolean applies(OliviaDbPersistentEntity<?> e, OliviaDbPersistentProperty p, byte[] b) {
        When w = p.when();
        if (w == null) {
            return true;
        }
        OliviaDbPersistentProperty d = e.fields().stream()
                .filter(x -> x.fieldName().equals(w.field()))
                .findFirst()
                .orElseThrow();
        String v = String.valueOf(decode(d, b, d.field().offset()));
        return Arrays.asList(w.values()).contains(v);
    }

    /** The field values of segment bytes, by property name (variants not selected are absent). */
    Map<String, Object> values(OliviaDbPersistentEntity<?> e, byte[] b) {
        Map<String, Object> m = new HashMap<>();
        for (OliviaDbPersistentProperty p : e.fields()) {
            if (applies(e, p, b)) {
                m.put(p.getName(), decode(p, b, p.field().offset()));
            }
        }
        return m;
    }

    /** The fields of a field-sensitive view: the properties' fields one after another from offset 0. */
    Map<String, Object> viewValues(List<OliviaDbPersistentProperty> view, byte[] b) {
        Map<String, Object> m = new HashMap<>();
        int off = 0;
        for (OliviaDbPersistentProperty p : view) {
            m.put(p.getName(), decode(p, b, off));
            off += p.field().length();
        }
        return m;
    }

    /** An object of the segment type from segment bytes; child collections from {@code children}. */
    @SuppressWarnings("unchecked")
    <T> T read(OliviaDbPersistentEntity<T> e, byte[] b, Function<OliviaDbPersistentProperty, Object> children) {
        Map<String, Object> vals = values(e, b);
        for (OliviaDbPersistentProperty c : e.children()) {
            vals.put(c.getName(), children.apply(c));
        }
        ParameterValueProvider<OliviaDbPersistentProperty> pv = new ParameterValueProvider<>() {
            @Override
            public <X> X getParameterValue(Parameter<X, OliviaDbPersistentProperty> parameter) {
                return (X) vals.get(parameter.getName());
            }
        };
        T obj = instantiators.getInstantiatorFor(e).createInstance(e, pv);
        PersistentPropertyAccessor<T> acc = e.getPropertyAccessor(obj);
        e.doWithProperties((OliviaDbPersistentProperty p) -> {
            if (!e.isCreatorArgument(p) && !p.isTransient() && vals.containsKey(p.getName())) {
                acc.setProperty(p, vals.get(p.getName()));
            }
        });
        return acc.getBean();
    }

    /**
     * Segment bytes for an object: bytes the type does not map (gaps, variants not selected)
     * are blanks, or taken from {@code base} (the segment as it was read: a REPL keeps what
     * the type does not map).
     */
    byte[] write(OliviaDbPersistentEntity<?> e, Object obj, byte[] base) {
        int len = e.length();
        byte[] b = new byte[len];
        if (base != null) {
            System.arraycopy(base, 0, b, 0, Math.min(base.length, len));
        } else {
            Arrays.fill(b, " ".getBytes(cs)[0]);
        }
        PersistentPropertyAccessor<?> acc = e.getPropertyAccessor(obj);
        List<OliviaDbPersistentProperty> fs = e.fields();
        for (int pass = 0; pass < 2; pass++) {
            for (OliviaDbPersistentProperty p : fs) {
                if ((p.when() != null) != (pass == 1)) {
                    continue;
                }
                Object v = acc.getProperty(p);
                if (v == null) {
                    continue;
                }
                if (p.when() != null && !applies(e, p, b)) {
                    throw new CodecException(e.segmentName() + "." + p.fieldName() + " is set, but "
                            + p.when().field() + " selects another variant");
                }
                encode(p, v, b, p.field().offset());
            }
        }
        return b;
    }

    /** The key field's bytes of an object, or an empty array for a segment type without a key. */
    byte[] key(OliviaDbPersistentEntity<?> e, Object obj) {
        OliviaDbPersistentProperty id = e.getIdProperty();
        if (id == null) {
            return new byte[0];
        }
        Object v = e.getPropertyAccessor(obj).getProperty(id);
        if (v == null) {
            throw new MappingException(e.getType().getSimpleName() + ": the key " + id.getName() + " is null");
        }
        return encodeValue(id, v);
    }

    /** The key field's bytes within segment bytes. */
    static byte[] key(OliviaDbPersistentEntity<?> e, byte[] b) {
        OliviaDbPersistentProperty id = e.getIdProperty();
        if (id == null) {
            return new byte[0];
        }
        Field f = id.field();
        return Arrays.copyOfRange(b, f.offset(), f.offset() + f.length());
    }
}
