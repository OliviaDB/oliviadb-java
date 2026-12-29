// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.internal;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Case;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Discriminator;
import com.oliviadb.client.schema.EntityVersion;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.SchemaException;
import com.oliviadb.client.schema.UnknownCase;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** The cases of a sealed type and what they have in common (spec sdk-model.md 1.5). */
public final class Variants {
    private Variants() {}

    /** The discriminator the class declares for its node, or null. */
    public static String discriminator(Class<?> base) {
        Aggregate a = base.getAnnotation(Aggregate.class);
        Child c = base.getAnnotation(Child.class);
        String d = a != null ? a.discriminator() : c != null ? c.discriminator() : "";
        return d.isEmpty() ? null : d;
    }

    /** The case classes, in the order of the {@code permits} clause. */
    public static List<Class<?>> cases(Class<?> base) {
        List<Class<?>> out = new ArrayList<>();
        Class<?>[] permitted = base.getPermittedSubclasses();
        if (permitted == null) {
            throw new SchemaException(base.getSimpleName() + ": a type with a discriminator is sealed");
        }
        Set<String> members = new LinkedHashSet<>();
        for (Class<?> c : permitted) {
            Case[] marks = c.getAnnotationsByType(Case.class);
            if (marks.length == 0) {
                if (!c.isAnnotationPresent(UnknownCase.class)) {
                    throw new SchemaException(c.getSimpleName() + ": mark it @Case or @UnknownCase");
                }
                continue;
            }
            for (Case mark : marks) {
                if (!members.add(mark.name())) {
                    throw new SchemaException(base.getSimpleName() + ": two cases of member " + mark.name());
                }
            }
            out.add(c);
        }
        if (out.isEmpty()) {
            throw new SchemaException(base.getSimpleName() + ": no permitted subclass is a @Case");
        }
        return out;
    }

    /** The {@code @UnknownCase} class, or null. */
    public static Class<?> unknown(Class<?> base) {
        return Arrays.stream(base.getPermittedSubclasses())
                .filter(c -> c.isAnnotationPresent(UnknownCase.class))
                .findFirst()
                .orElse(null);
    }

    /** The instance fields of a class, the inherited ones first. */
    public static List<java.lang.reflect.Field> fields(Class<?> c) {
        List<java.lang.reflect.Field> out = new ArrayList<>();
        if (c.getSuperclass() != null && c.getSuperclass() != Object.class && c.getSuperclass() != Record.class) {
            out.addAll(fields(c.getSuperclass()));
        }
        if (c.isRecord()) {
            for (var rc : c.getRecordComponents()) {
                try {
                    out.add(c.getDeclaredField(rc.getName()));
                } catch (NoSuchFieldException e) {
                    throw new SchemaException(c.getSimpleName() + "." + rc.getName() + ": no field", e);
                }
            }
        } else {
            for (var f : c.getDeclaredFields()) {
                if (!f.isSynthetic() && !Modifier.isStatic(f.getModifiers())) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    /**
     * The common members of a sealed type: of a class, its own fields; of an interface, those that it declares as
     * methods, in the order of the first case and marked alike in every case.
     */
    public static List<java.lang.reflect.Field> common(Class<?> base) {
        if (!base.isInterface()) {
            return fields(base);
        }
        Set<String> declared = new LinkedHashSet<>();
        for (var m : base.getMethods()) {
            if (m.getParameterCount() == 0 && !Modifier.isStatic(m.getModifiers())) {
                declared.add(m.getName());
            }
        }
        List<Class<?>> cases = cases(base);
        List<java.lang.reflect.Field> out = fields(cases.get(0)).stream()
                .filter(f -> declared.contains(f.getName()))
                .toList();
        for (var f : out) {
            for (Class<?> other : cases) {
                var there = fields(other).stream()
                        .filter(x -> x.getName().equals(f.getName()))
                        .findFirst()
                        .orElse(null);
                if (there == null
                        || !Objects.equals(there.getAnnotation(Key.class), f.getAnnotation(Key.class))
                        || !Objects.equals(there.getAnnotation(Field.class), f.getAnnotation(Field.class))
                        || there.isAnnotationPresent(Discriminator.class) != f.isAnnotationPresent(Discriminator.class)
                        || there.isAnnotationPresent(EntityVersion.class) != f.isAnnotationPresent(EntityVersion.class)
                        || there.isAnnotationPresent(ChildCollection.class)
                                != f.isAnnotationPresent(ChildCollection.class)) {
                    throw new SchemaException(base.getSimpleName() + "." + f.getName() + ": every case declares it,"
                            + " marked alike (" + other.getSimpleName() + ")");
                }
            }
        }
        return out;
    }
}
