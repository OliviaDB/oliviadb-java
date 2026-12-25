// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Code-first schemas: annotated classes become the {@code .olv} schema text (docs: Code-first
 * schemas). The {@code .olv} is the source of truth: this class writes it in the layout of
 * {@code oliviadb schema fmt} and leaves every check to {@code oliviadb schema check}.
 *
 * <pre>{@code
 * @Aggregate record Customer(@Key(type = "string(12)") String id,
 *                            @com.oliviadb.client.schema.Field(type = "string(80)") String name) {}
 * String olv = SchemaEmitter.emit("bank", 1, Customer.class);
 * }</pre>
 */
public final class SchemaEmitter {
    private SchemaEmitter() {}

    /** The schema of the classes ({@code @Aggregate}, {@code @Child}) as {@code .olv} text. */
    public static String emit(String name, int version, Class<?>... classes) {
        List<Class<?>> all = List.of(classes);
        StringBuilder out = new StringBuilder("schema ")
                .append(ident(name))
                .append(" version ")
                .append(version)
                .append('\n');
        for (Class<?> c : all) {
            if (c.isAnnotationPresent(Aggregate.class)) {
                out.append('\n');
                node(c, "", all, out);
            }
        }
        for (Class<?> c : all) {
            if (c.isAnnotationPresent(Child.class)
                    && !all.contains(c.getAnnotation(Child.class).parent())) {
                throw new SchemaException(c.getSimpleName() + ": its parent "
                        + c.getAnnotation(Child.class).parent().getSimpleName() + " is not among the classes");
            }
        }
        boolean first = true;
        for (Class<?> c : all) {
            for (Index i : c.getAnnotationsByType(Index.class)) {
                if (first) {
                    out.append('\n');
                    first = false;
                }
                out.append("index ")
                        .append(ident(i.name()))
                        .append(" on ")
                        .append(path(c))
                        .append('(')
                        .append(String.join(", ", i.fields()))
                        .append(')')
                        .append(i.unique() ? " unique" : "")
                        .append(i.async() ? " async" : "")
                        .append('\n');
            }
        }
        for (Class<?> c : all) {
            for (Profile p : c.getAnnotationsByType(Profile.class)) {
                if (!p.service().isEmpty() && !p.agent().isEmpty()) {
                    throw new SchemaException("profile " + p.name() + ": a service or an agent, not both");
                }
                String who = !p.service().isEmpty()
                        ? " for service " + quote(p.service())
                        : !p.agent().isEmpty() ? " for agent " + quote(p.agent()) : "";
                out.append("\nprofile ").append(ident(p.name())).append(who).append(" {\n");
                boolean hasConsistency = false;
                boolean hasTxn = false;
                for (String s : p.settings()) {
                    String trimmed = s.trim();
                    if (trimmed.startsWith("consistency ")) {
                        hasConsistency = true;
                    } else if (trimmed.startsWith("txn scope ")) {
                        hasTxn = true;
                    }
                }
                if (!hasConsistency) {
                    out.append("  consistency strong\n");
                }
                if (!hasTxn) {
                    out.append("  txn scope aggregate\n");
                }
                for (String s : p.settings()) {
                    out.append("  ").append(s).append('\n');
                }
                for (String g : p.grants()) {
                    out.append("  ").append(g).append('\n');
                }
                out.append("}\n");
            }
        }
        return out.toString();
    }

    static String typeName(Class<?> c) {
        Aggregate a = c.getAnnotation(Aggregate.class);
        Child ch = c.getAnnotation(Child.class);
        String n = a != null ? a.name() : ch != null ? ch.name() : null;
        if (n == null) {
            throw new SchemaException(c.getSimpleName() + ": not marked with @Aggregate or @Child");
        }
        return n.isEmpty() ? c.getSimpleName() : n;
    }

    static String path(Class<?> c) {
        Child ch = c.getAnnotation(Child.class);
        return ch == null ? typeName(c) : path(ch.parent()) + "/" + typeName(c);
    }

    private static void node(Class<?> c, String ind, List<Class<?>> all, StringBuilder out) {
        Aggregate a = c.getAnnotation(Aggregate.class);
        Child ch = c.getAnnotation(Child.class);
        if (a != null && ch != null) {
            throw new SchemaException(c.getSimpleName() + ": @Aggregate and @Child, one of them");
        }
        List<String> keys = new ArrayList<>();
        java.util.Set<String> keyNames = new java.util.HashSet<>();
        Map<Integer, String> numbers = new LinkedHashMap<>();
        StringBuilder fields = new StringBuilder();
        for (Member m : members(c)) {
            Key k = m.annotation(Key.class);
            com.oliviadb.client.schema.Field f = m.annotation(com.oliviadb.client.schema.Field.class);
            String where = c.getSimpleName() + "." + m.name();
            if (k != null == (f != null)) {
                throw new SchemaException(where + ": exactly one of @Key and @Field");
            }
            if (k != null) {
                if (m.optionalType()) {
                    throw new SchemaException(where + ": a key part cannot be optional");
                }
                if (!keyNames.add(m.name())) {
                    throw new SchemaException(c.getSimpleName() + ": duplicate key part " + m.name());
                }
                keys.add(ident(m.name()) + ": " + type(where, k.type(), m.type()) + (k.desc() ? " desc" : ""));
                continue;
            }
            if (f.number() < 0) {
                throw new SchemaException(where + ": field numbers start at 1");
            }
            if (f.number() != 0 && numbers.put(f.number(), m.name()) != null) {
                throw new SchemaException(c.getSimpleName() + ": field number " + f.number() + " used twice");
            }
            fields.append(ind)
                    .append("  ")
                    .append(f.number() == 0 ? "" : f.number() + " ")
                    .append(ident(m.name()))
                    .append(": ")
                    .append(type(where, f.type(), m.type()));
            for (String old : f.renamedFrom()) {
                fields.append(" renamed from ").append(ident(old));
            }
            if (f.optional() || m.optionalType()) {
                fields.append(" optional");
            }
            if (f.pii()) {
                fields.append(f.piiClass().isEmpty() ? " pii" : " pii(" + f.piiClass() + ")");
            }
            if (!f.label().isEmpty()) {
                fields.append(' ').append(quote(f.label()));
            }
            if (!f.description().isEmpty()) {
                fields.append(" description ").append(quote(f.description()));
            }
            fields.append('\n');
        }
        if (a != null) {
            out.append("aggregate ")
                    .append(ident(typeName(c)))
                    .append(a.root().isEmpty() ? "" : " root " + ident(a.root()))
                    .append(" {\n");
            if (!keys.isEmpty()) {
                out.append(ind)
                        .append("  key ")
                        .append(String.join(", ", keys))
                        .append(a.duplicate() ? " duplicate" : "")
                        .append('\n');
            } else if (a.ordered()) {
                out.append(ind).append("  ordered\n");
            }
            if (!a.history().isEmpty()) {
                out.append(ind).append("  history ").append(a.history()).append('\n');
            }
            if (!a.subject().isEmpty()) {
                out.append(ind).append("  subject ").append(a.subject()).append('\n');
            }
        } else if (ch != null) {
            if (keys.isEmpty()) {
                out.append(ind)
                        .append("child ")
                        .append(ident(typeName(c)))
                        .append(ch.ordered() ? " ordered" : "")
                        .append(" {\n");
            } else {
                out.append(ind)
                        .append("child ")
                        .append(ident(typeName(c)))
                        .append(" [")
                        .append(String.join(", ", keys))
                        .append("] ")
                        .append(ch.unique() ? "unique" : "duplicate")
                        .append(" {\n");
            }
        } else {
            throw new SchemaException(c.getSimpleName() + ": not marked with @Aggregate or @Child");
        }
        for (String name : a != null ? a.removed() : ch.removed()) {
            out.append(ind).append("  removed ").append(ident(name)).append('\n');
        }
        out.append(fields);
        for (Class<?> k : all) {
            Child kc = k.getAnnotation(Child.class);
            if (kc != null && kc.parent() == c) {
                node(k, ind + "  ", all, out);
            }
        }
        out.append(ind).append("}\n");
    }

    /** {@code type} is the Java type with an {@code Optional<T>} unwrapped to {@code T}. */
    private record Member(
            String name, Class<?> type, boolean optionalType, java.lang.reflect.AnnotatedElement element) {
        Member(String name, java.lang.reflect.Field field) {
            this(name, unwrap(field.getGenericType(), field.getType()), isOptional(field.getType()), field);
        }

        private static boolean isOptional(Class<?> c) {
            return c == java.util.Optional.class
                    || c == java.util.OptionalInt.class
                    || c == java.util.OptionalLong.class
                    || c == java.util.OptionalDouble.class;
        }

        private static Class<?> unwrap(java.lang.reflect.Type generic, Class<?> raw) {
            if (raw == java.util.OptionalInt.class) {
                return int.class;
            } else if (raw == java.util.OptionalLong.class) {
                return long.class;
            } else if (raw == java.util.OptionalDouble.class) {
                return double.class;
            } else if (raw == java.util.Optional.class) {
                if (generic instanceof java.lang.reflect.ParameterizedType p
                        && p.getActualTypeArguments()[0] instanceof Class<?> inner) {
                    return inner;
                }
                return Object.class; // no type to infer: the annotation must give it
            }
            return raw;
        }

        <A extends java.lang.annotation.Annotation> A annotation(Class<A> a) {
            return element.getAnnotation(a);
        }
    }

    private static List<Member> members(Class<?> c) {
        List<Member> out = new ArrayList<>();
        if (c.isRecord()) {
            for (RecordComponent rc : c.getRecordComponents()) {
                try {
                    // The annotation sits on the component, and on the field and accessor when its target allows.
                    out.add(new Member(rc.getName(), c.getDeclaredField(rc.getName())));
                } catch (NoSuchFieldException e) {
                    throw new SchemaException(c.getSimpleName() + "." + rc.getName() + ": no field", e);
                }
            }
        } else {
            // Walk superclasses base-first so inherited @Key/@Field members are included (#923).
            List<Class<?>> chain = new ArrayList<>();
            for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                chain.add(cur);
            }
            java.util.Collections.reverse(chain);
            Map<String, Member> byName = new LinkedHashMap<>();
            for (Class<?> cur : chain) {
                for (Field f : cur.getDeclaredFields()) {
                    if (!f.isSynthetic() && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        byName.put(f.getName(), new Member(f.getName(), f));
                    }
                }
            }
            out.addAll(byName.values());
        }
        for (Member m : out) {
            if (m.annotation(Key.class) == null && m.annotation(com.oliviadb.client.schema.Field.class) == null) {
                throw new SchemaException(c.getSimpleName() + "." + m.name() + ": use @Key or @Field");
            }
        }
        return out;
    }

    private static String type(String where, String declared, Class<?> java) {
        if (!declared.isEmpty()) {
            return declared;
        }
        if (java == boolean.class || java == Boolean.class) {
            return "bool";
        } else if (java == byte.class || java == Byte.class) {
            return "int8";
        } else if (java == short.class || java == Short.class) {
            return "int16";
        } else if (java == int.class || java == Integer.class) {
            return "int32";
        } else if (java == long.class || java == Long.class) {
            return "int64";
        } else if (java == double.class || java == Double.class) {
            return "float64";
        } else if (java == LocalDate.class) {
            return "date";
        } else if (java == Instant.class) {
            return "timestamp";
        } else if (java.isEnum()) {
            StringBuilder b = new StringBuilder("enum { ");
            Object[] cs = java.getEnumConstants();
            for (int i = 0; i < cs.length; i++) {
                String n = ((Enum<?>) cs[i]).name();
                b.append(i > 0 ? ", " : "").append(n).append(" = ").append(quote(n));
            }
            return b.append(" }").toString();
        }
        throw new SchemaException(where + ": give its type (string(n), decimal(p,s), bytes(n), text, ...)");
    }

    private static String quote(String s) {
        String escaped = s.replace("\\", "\\\\").replace("\"", "\\\"");
        return '"' + escaped.replace("\n", "\\n").replace("\t", "\\t") + '"';
    }

    private static String ident(String s) {
        return s.matches("[A-Za-z_#@$][A-Za-z0-9_#@$]*(-[A-Za-z0-9_#@$]+)*") ? s : "`" + s + "`";
    }
}
