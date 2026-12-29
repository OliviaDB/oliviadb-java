// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import com.oliviadb.client.internal.Variants;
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
 * {@snippet :
 * import com.oliviadb.client.schema.Aggregate;
 * import com.oliviadb.client.schema.Field;
 * import com.oliviadb.client.schema.Key;
 * import com.oliviadb.client.schema.SchemaEmitter;
 * @Aggregate
 * record Customer(@Key(type = "string(12)") String id, @Field(type = "string(80)") String name) {}
 * String olv = SchemaEmitter.emit("bank", 1, Customer.class);
 * System.out.println(olv);
 * }
 */
public final class SchemaEmitter {
    private SchemaEmitter() {}

    /**
     * The schema of the classes ({@code @Aggregate}, {@code @Child}) as {@code .olv} text.
     *
     * @throws SchemaException if a class with {@code @Key} or {@code @Field} members is not marked as a
     *     node, if none of the classes is an {@code @Aggregate}, or if a {@code @Child} names a parent that
     *     is not among {@code classes}
     */
    public static String emit(String name, int version, Class<?>... classes) {
        List<Class<?>> all = List.of(classes);
        for (Class<?> c : all) {
            // A node class that lost its mark would be left out without a word; so would every class
            // of a list with no aggregate. Other unmarked classes (values, projections) add nothing.
            if (!c.isAnnotationPresent(Aggregate.class)
                    && !c.isAnnotationPresent(Child.class)
                    && !c.isAnnotationPresent(Case.class)
                    && !c.isAnnotationPresent(Projection.class)
                    && (declaresKeyOrField(c) || all.stream().noneMatch(a -> a.isAnnotationPresent(Aggregate.class)))) {
                throw new SchemaException(c.getSimpleName() + ": not marked with @Aggregate or @Child");
            }
        }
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
                    ProfileSettings.check(p.name(), s);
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
                    ProfileSettings.checkGrant(p.name(), g);
                    out.append("  ").append(g).append('\n');
                }
                out.append("}\n");
            }
        }
        return out.toString();
    }

    private static boolean declaresKeyOrField(Class<?> c) {
        for (Field f : c.getDeclaredFields()) {
            if (f.isAnnotationPresent(Key.class) || f.isAnnotationPresent(com.oliviadb.client.schema.Field.class)) {
                return true;
            }
        }
        return false;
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
        String discriminator = Variants.discriminator(c);
        fields(
                c,
                discriminator == null ? members(c) : marked(c, Variants.common(c)),
                ind,
                keys,
                keyNames,
                numbers,
                fields);
        if (discriminator != null) {
            variant(c, discriminator, ind, keys, keyNames, numbers, fields);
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
                if (!ch.unique() && !ch.duplicate()) {
                    System.getLogger(SchemaEmitter.class.getName())
                            .log(
                                    System.Logger.Level.WARNING,
                                    typeName(ch.parent()) + "/" + typeName(c)
                                            + ": says neither unique nor duplicate; 0.7 emits duplicate, 0.8 will emit unique; write the one you mean");
                }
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
        for (Condition cond : c.getAnnotationsByType(Condition.class)) {
            out.append(ind)
                    .append("  condition ")
                    .append(ident(cond.name()))
                    .append(": ")
                    .append(cond.value())
                    .append('\n');
        }
        for (Class<?> k : all) {
            Child kc = k.getAnnotation(Child.class);
            if (kc != null && kc.parent() == c) {
                node(k, ind + "  ", all, out);
            }
        }
        out.append(ind).append("}\n");
    }

    private static void fields(
            Class<?> c,
            List<Member> of,
            String ind,
            List<String> keys,
            java.util.Set<String> keyNames,
            Map<Integer, String> numbers,
            StringBuilder fields) {
        for (Member m : of) {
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
                keys.add(ident(m.name()) + ": " + type(where, k.type(), m, m.type()) + (k.desc() ? " desc" : ""));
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
                    .append(type(where, f.type(), m, m.type()));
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
    }

    /** The discriminator and the {@code variant on} block, a block for each case class (spec sdk-model.md 1.5). */
    private static void variant(
            Class<?> base,
            String discriminator,
            String ind,
            List<String> keys,
            java.util.Set<String> keyNames,
            Map<Integer, String> numbers,
            StringBuilder out) {
        Aggregate a = base.getAnnotation(Aggregate.class);
        int number = a != null
                ? a.discriminatorNumber()
                : base.getAnnotation(Child.class).discriminatorNumber();
        if (number != 0 && numbers.put(number, discriminator) != null) {
            throw new SchemaException(base.getSimpleName() + ": field number " + number + " used twice");
        }
        List<String> common = Variants.common(base).stream().map(Field::getName).toList();
        List<String> members = new ArrayList<>();
        StringBuilder blocks = new StringBuilder();
        for (Class<?> k : Variants.cases(base)) {
            List<String> names = new ArrayList<>();
            for (Case mark : k.getAnnotationsByType(Case.class)) {
                members.add(ident(mark.name()) + " = " + quote(mark.code()));
                names.add(ident(mark.name()));
            }
            blocks.append(ind).append("    ").append(String.join(", ", names)).append(" {\n");
            List<Field> own = Variants.fields(k).stream()
                    .filter(f -> !common.contains(f.getName()))
                    .toList();
            for (Member m : marked(k, own)) {
                Key key = m.annotation(Key.class);
                com.oliviadb.client.schema.Field f = m.annotation(com.oliviadb.client.schema.Field.class);
                if (key != null || f.optional() || m.optionalType()) {
                    throw new SchemaException(
                            k.getSimpleName() + "." + m.name() + ": a field of a case is no key and not optional");
                }
            }
            fields(k, marked(k, own), ind + "    ", keys, keyNames, numbers, blocks);
            blocks.append(ind).append("    }\n");
        }
        out.append(ind)
                .append("  ")
                .append(number == 0 ? "" : number + " ")
                .append(ident(discriminator))
                .append(": enum { ")
                .append(String.join(", ", members))
                .append(" }\n")
                .append(ind)
                .append("  variant on ")
                .append(ident(discriminator))
                .append(" {\n")
                .append(blocks)
                .append(ind)
                .append("  }\n");
    }

    /** The members among these fields that the schema has, each marked. */
    private static List<Member> marked(Class<?> c, List<Field> of) {
        List<Member> out = new ArrayList<>();
        of.forEach(f -> out.add(new Member(f.getName(), f)));
        return schemaMembers(c, out);
    }

    /** {@code type} is the Java type with an {@code Optional<T>} unwrapped to {@code T}. */
    private record Member(
            String name,
            Class<?> type,
            boolean optionalType,
            java.lang.reflect.AnnotatedElement element,
            java.lang.reflect.Type generic) {
        Member(String name, java.lang.reflect.Field field) {
            this(
                    name,
                    unwrap(field.getGenericType(), field.getType()),
                    isOptional(field.getType()),
                    field,
                    field.getGenericType());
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
                if (generic instanceof java.lang.reflect.ParameterizedType p) {
                    if (p.getActualTypeArguments()[0] instanceof Class<?> inner) {
                        return inner;
                    }
                    if (p.getActualTypeArguments()[0] instanceof java.lang.reflect.ParameterizedType q
                            && q.getRawType() instanceof Class<?> raw2) {
                        return raw2;
                    }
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
        return schemaMembers(c, out);
    }

    private static List<Member> schemaMembers(Class<?> c, List<Member> out) {
        // Not fields of the schema: the children and the version the model shows, and the discriminator, which
        // the variant declares.
        out.removeIf(m -> m.annotation(ChildCollection.class) != null
                || m.annotation(EntityVersion.class) != null
                || m.annotation(Discriminator.class) != null);
        for (Member m : out) {
            if (m.annotation(Key.class) == null && m.annotation(com.oliviadb.client.schema.Field.class) == null) {
                throw new SchemaException(c.getSimpleName() + "." + m.name() + ": use @Key or @Field");
            }
        }
        return out;
    }

    private static String type(String where, String declared, Member m, Class<?> java) {
        if (!declared.isEmpty()) {
            return declared;
        }
        if (java == com.oliviadb.client.model.Ref.class) {
            Class<?> target = typeArgument(m.generic());
            if (target == null) {
                throw new SchemaException(where + ": Ref needs its target class, Ref<Customer>");
            }
            return "ref " + path(target);
        }
        if (isValue(java)) {
            java.lang.reflect.RecordComponent c = java.getRecordComponents()[0];
            java.lang.reflect.AnnotatedElement inner;
            try {
                inner = java.getDeclaredField(c.getName());
            } catch (NoSuchFieldException e) {
                throw new SchemaException(where + ": no field " + c.getName(), e);
            }
            Member sized = new Member(c.getName(), c.getType(), false, inner, c.getGenericType());
            // A mark on the field using the value type wins over the one inside the type.
            String own = sized(m.element(), c.getType());
            return own != null ? own : type(where, "", sized, c.getType());
        }
        String sized = sized(m.element(), java);
        if (sized != null) {
            return sized;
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
                Enum<?> e = (Enum<?>) cs[i];
                String n = e instanceof com.oliviadb.client.dsl.Wire w ? w.wire() : e.name();
                Code code;
                try {
                    code = java.getField(e.name()).getAnnotation(Code.class);
                } catch (NoSuchFieldException x) {
                    throw new SchemaException(where + ": no constant " + e.name(), x);
                }
                b.append(i > 0 ? ", " : "")
                        .append(ident(n))
                        .append(" = ")
                        .append(quote(code == null ? n : code.value()));
            }
            return b.append(" }").toString();
        }
        if (!java.isPrimitive() && !java.isArray() && !java.getName().startsWith("java.")) {
            throw new SchemaException(where + ": " + java.getSimpleName()
                    + " is not a field type. A value type is a record with one component; store the parts of a"
                    + " value of several parts as fields of their own, or make them a child");
        }
        throw new SchemaException(where + ": give its type (string(n), decimal(p,s), bytes(n), text, ...)");
    }

    /** A value type: a record with one component that is not a node. */
    private static boolean isValue(Class<?> c) {
        return c.isRecord()
                && c.getRecordComponents().length == 1
                && !c.isAnnotationPresent(Aggregate.class)
                && !c.isAnnotationPresent(Child.class);
    }

    private static Class<?> typeArgument(java.lang.reflect.Type generic) {
        if (generic instanceof java.lang.reflect.ParameterizedType p) {
            java.lang.reflect.Type a = p.getActualTypeArguments()[0];
            if (p.getRawType() == java.util.Optional.class) {
                return typeArgument(a);
            }
            return a instanceof Class<?> c ? c : null;
        }
        return null;
    }

    /** The type a standard size mark gives (Jakarta or javax {@code @Size}, {@code @Digits}); null for none. */
    private static String sized(java.lang.reflect.AnnotatedElement element, Class<?> java) {
        for (java.lang.annotation.Annotation a : element.getAnnotations()) {
            String n = a.annotationType().getName();
            if (!n.startsWith("jakarta.validation.constraints.") && !n.startsWith("javax.validation.constraints.")) {
                continue;
            }
            if (n.endsWith(".Size") && java == String.class) {
                if (number(a, "min") > 0) {
                    throw new SchemaException(
                            "@Size(min = ..): the schema has no least length; declare the field's type, or a condition");
                }
                int max = number(a, "max");
                if (max != Integer.MAX_VALUE) {
                    // @Size counts characters, so the limit is in characters (schema.md: string(n chars)).
                    return "string(" + max + " chars)";
                }
            } else if (n.endsWith(".Digits") && java == java.math.BigDecimal.class) {
                int scale = number(a, "fraction");
                return "decimal(" + (number(a, "integer") + scale) + "," + scale + ")";
            }
        }
        return null;
    }

    private static int number(java.lang.annotation.Annotation a, String member) {
        try {
            return (Integer) a.annotationType().getMethod(member).invoke(a);
        } catch (ReflectiveOperationException e) {
            throw new SchemaException(a.annotationType().getName() + "." + member + ": " + e.getMessage(), e);
        }
    }

    private static String quote(String s) {
        String escaped = s.replace("\\", "\\\\").replace("\"", "\\\"");
        return '"' + escaped.replace("\n", "\\n").replace("\t", "\\t") + '"';
    }

    private static String ident(String s) {
        return s.matches("[A-Za-z_#@$][A-Za-z0-9_#@$]*(-[A-Za-z0-9_#@$]+)*") ? s : "`" + s + "`";
    }
}
