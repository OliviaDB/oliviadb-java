// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;

/** Reflection on the application's classes, with its refusals made plain. */
final class Reflect {
    private Reflect() {}

    static Field field(Class<?> c, String name) {
        for (Class<?> at = c; at != null; at = at.getSuperclass()) {
            try {
                Field f = at.getDeclaredField(name);
                open(f, c);
                return f;
            } catch (NoSuchFieldException e) {
                // declared further up
            }
        }
        throw new IllegalArgumentException(c.getSimpleName() + " has no field " + name);
    }

    private static void open(java.lang.reflect.AccessibleObject o, Class<?> c) {
        if (!o.trySetAccessible()) {
            throw new IllegalArgumentException(c.getName()
                    + ": open its package to the module com.oliviadb.client (opens " + c.getPackageName() + ")");
        }
    }

    static Object get(Field f, Object o) {
        try {
            return f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static void set(Field f, Object o, Object v) {
        try {
            f.set(o, v);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A record's canonical constructor. */
    static Constructor<?> canonical(Class<?> c) {
        try {
            Constructor<?> k = c.getDeclaredConstructor(Arrays.stream(c.getRecordComponents())
                    .map(RecordComponent::getType)
                    .toArray(Class<?>[]::new));
            open(k, c);
            return k;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    static Constructor<?> noArguments(Class<?> c) {
        try {
            Constructor<?> k = c.getDeclaredConstructor();
            open(k, c);
            return k;
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    c.getSimpleName() + ": a class of the model has a constructor without arguments");
        }
    }

    /** Runs a constructor; what it throws comes out as it is. */
    static Object create(Constructor<?> k, Object... args) {
        try {
            return k.newInstance(args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            if (e.getCause() instanceof Error r) {
                throw r;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InstantiationException | IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
