// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.dsl.DecodeException;
import com.oliviadb.client.dsl.Values;
import com.oliviadb.client.dsl.Wire;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.v2.KeyText;
import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** The wire form of the values of a model: by the value's class on the way out, by the declared type on the way in. */
final class Codecs {
    private Codecs() {}

    /** A value type: a record with one component that is not a node. */
    static boolean isValue(Class<?> c) {
        return c.isRecord()
                && c.getRecordComponents().length == 1
                && !c.isAnnotationPresent(Aggregate.class)
                && !c.isAnnotationPresent(Child.class);
    }

    private static Object component(Object v) {
        RecordComponent rc = v.getClass().getRecordComponents()[0];
        return Reflect.get(Reflect.field(v.getClass(), rc.getName()), v);
    }

    /** The value without its wrappers: what is stored. */
    private static Object stored(Object v) {
        if (v instanceof Optional<?> o) {
            return stored(o.orElse(null));
        }
        if (v != null && isValue(v.getClass())) {
            return stored(component(v));
        }
        return v;
    }

    static JsonNode wire(Object value) {
        Object v = stored(value);
        if (v instanceof Ref<?> r) {
            return JsonNodeFactory.instance.textNode(r.keys);
        }
        if (v instanceof Enum<?> e) {
            return JsonNodeFactory.instance.textNode(e instanceof Wire w ? w.wire() : e.name());
        }
        if (v instanceof Byte || v instanceof Short) {
            v = ((Number) v).intValue();
        } else if (v instanceof Float f) {
            v = f.doubleValue();
        }
        return Values.toJson(v);
    }

    /** As {@code call}, a value the schema's types cannot hold named by its field (OliviaDB/oliviadb#363). */
    static JsonNode named(Info info, String field, Object value, Function<Object, JsonNode> call) {
        try {
            return call.apply(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(info.cls.getSimpleName() + "." + field + ": " + e.getMessage(), e);
        }
    }

    /** The wire form two equal values share: decimals without trailing zeros. */
    static JsonNode canonical(Object value) {
        Object v = stored(value);
        return wire(v instanceof BigDecimal d ? d.stripTrailingZeros() : v);
    }

    /** The key parts of one level as path text: percent-encoded, joined by commas. */
    static String keyText(List<Object> parts) {
        return String.join(",", parts.stream().map(Codecs::part).toList());
    }

    static String part(Object value) {
        JsonNode j = wire(value);
        return KeyText.encodePart(j.isTextual() ? j.textValue() : j.asText());
    }

    /** The kinds of schema type a Java type holds; empty: any. */
    static List<String> kinds(Class<?> c) {
        if (isValue(c)) {
            return kinds(c.getRecordComponents()[0].getType());
        }
        if (c == String.class) {
            return List.of("string", "text");
        }
        if (c == boolean.class || c == Boolean.class) {
            return List.of("bool");
        }
        if (c == BigDecimal.class) {
            return List.of("decimal");
        }
        if (c == LocalDate.class) {
            return List.of("date");
        }
        if (c == Instant.class) {
            return List.of("timestamp");
        }
        if (c == byte[].class) {
            return List.of("bytes");
        }
        if (c.isEnum()) {
            return List.of("enum");
        }
        if (c == Ref.class) {
            return List.of("ref");
        }
        if (isInteger(c)) {
            return List.of("int8", "int16", "int32", "int64", "uint8", "uint16", "uint32", "uint64");
        }
        if (c == double.class || c == Double.class || c == float.class || c == Float.class) {
            return List.of("float32", "float64");
        }
        return List.of();
    }

    static boolean isInteger(Class<?> c) {
        return c == byte.class
                || c == Byte.class
                || c == short.class
                || c == Short.class
                || c == int.class
                || c == Integer.class
                || c == long.class
                || c == Long.class
                || c == BigInteger.class;
    }

    static Class<?> boxed(Class<?> c) {
        return c.isPrimitive()
                ? java.lang.invoke.MethodType.methodType(c).wrap().returnType()
                : c;
    }

    /** The decoder of a declared type; a value it cannot read is a {@link DecodeException} naming {@code where}. */
    static Function<JsonNode, Object> decoder(Class<?> c, Type generic, String where) {
        Function<JsonNode, Object> f = decoder0(c, generic, where);
        return v -> {
            Object o;
            try {
                o = f.apply(v);
            } catch (DecodeException e) {
                throw e;
            } catch (RuntimeException e) {
                DecodeException d = new DecodeException(where + ": cannot read " + v + ": " + e.getMessage());
                d.addSuppressed(e); // its cause is set already: initCause would throw
                throw d;
            }
            if (o == null) {
                throw new DecodeException(where + ": cannot read " + v);
            }
            return o;
        };
    }

    private static Function<JsonNode, Object> decoder0(Class<?> c, Type generic, String where) {
        if (isValue(c)) {
            RecordComponent rc = c.getRecordComponents()[0];
            Function<JsonNode, Object> inner = decoder(rc.getType(), rc.getGenericType(), where);
            Constructor<?> make = Reflect.canonical(c);
            return v -> Reflect.create(make, inner.apply(v));
        }
        if (c == String.class) {
            return Values.STR;
        }
        if (c == boolean.class || c == Boolean.class) {
            return Values.BOOL;
        }
        if (isInteger(c)) {
            Class<?> t = boxed(c);
            return v -> {
                BigInteger b = (BigInteger) Values.UINT64.apply(v);
                if (b == null) {
                    return null;
                }
                if (t == BigInteger.class) {
                    return b;
                }
                if (t == Long.class) {
                    return b.longValueExact();
                }
                if (t == Integer.class) {
                    return b.intValueExact();
                }
                return t == Short.class ? (Object) b.shortValueExact() : (Object) b.byteValueExact();
            };
        }
        if (c == double.class || c == Double.class) {
            return Values.FLOAT64;
        }
        if (c == float.class || c == Float.class) {
            return v -> v.isNumber() ? (Object) v.floatValue() : null;
        }
        if (c == BigDecimal.class) {
            return Values.DECIMAL;
        }
        if (c == LocalDate.class) {
            return Values.DATE;
        }
        if (c == Instant.class) {
            return Values.TIMESTAMP;
        }
        if (c == byte[].class) {
            return Values.BYTES;
        }
        if (c.isEnum()) {
            Object[] members = c.getEnumConstants();
            return v -> {
                for (Object m : members) {
                    Enum<?> e = (Enum<?>) m;
                    if ((e instanceof Wire w ? w.wire() : e.name()).equals(v.textValue())) {
                        return e;
                    }
                }
                return null;
            };
        }
        if (c == Ref.class) {
            if (!(generic instanceof ParameterizedType p && p.getActualTypeArguments()[0] instanceof Class<?> target)) {
                throw new IllegalArgumentException(where + ": Ref needs its target class, Ref<Customer>");
            }
            return v -> v.isTextual() ? new Ref<>(target, v.textValue()) : null;
        }
        throw new IllegalArgumentException(where + ": " + c.getName() + " is not a type of the model");
    }
}
