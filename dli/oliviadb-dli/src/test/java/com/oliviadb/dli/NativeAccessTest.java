// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.dli.jni.Jni;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

/**
 * Security review SEC-10: the JNI class took C pointers as public {@code long} arguments, so any
 * code on the class path could pass a made-up or stale one. The native methods are now in a
 * package-private class, and the public calls ({@link Jni}) take handles only they make. No
 * native library is needed: this looks at the classes only.
 */
class NativeAccessTest {
    @Test
    void theNativeMethodsAreNotPublic() throws ClassNotFoundException {
        Class<?> n = Class.forName("com.oliviadb.dli.jni.Native");
        assertFalse(Modifier.isPublic(n.getModifiers()), "class Native is public");
        for (Method m : n.getDeclaredMethods()) {
            assertFalse(Modifier.isPublic(m.getModifiers()), "Native." + m.getName() + " is public");
        }
    }

    @Test
    void handlesCannotBeMadeOrRead() {
        for (Class<?> h : new Class<?>[] {Jni.Sys.class, Jni.Prog.class}) {
            for (Constructor<?> c : h.getDeclaredConstructors()) {
                assertTrue(Modifier.isPrivate(c.getModifiers()), h.getSimpleName() + " has a non-private constructor");
            }
            for (Field f : h.getDeclaredFields()) {
                assertTrue(
                        Modifier.isPrivate(f.getModifiers()),
                        h.getSimpleName() + "." + f.getName() + " is not private");
            }
            for (Method m : h.getDeclaredMethods()) {
                assertFalse(
                        Modifier.isPublic(m.getModifiers()) && m.getReturnType() == long.class,
                        h.getSimpleName() + "." + m.getName() + " gives the pointer");
            }
        }
        // No public call of the facade takes or gives a pointer as a long, except values that
        // are not handles (versions, counts, layout numbers, program numbers).
        for (Method m : Jni.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers())) {
                continue;
            }
            for (Class<?> p : m.getParameterTypes()) {
                if (p == long.class) {
                    assertTrue(
                            java.util.Set.of("scheduleAt", "versionAt", "exportJson", "programOutcome")
                                    .contains(m.getName()),
                            "Jni." + m.getName() + " takes a long");
                }
            }
        }
        assertEquals("Sys", Jni.Sys.class.getSimpleName());
        assertThrows(NullPointerException.class, () -> Jni.pcbCount(null));
    }
}
