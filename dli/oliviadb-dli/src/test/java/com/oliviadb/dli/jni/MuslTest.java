// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.jni;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What musl's loader says is answered with where to go, what glibc's says is left (OliviaDB/oliviadb#943). */
class MuslTest {
    @Test
    void muslRefusalIsExplainedWithTheOriginalAsCause() {
        var alpine = new UnsatisfiedLinkError(
                "/t/x.so: Error loading shared library ld-linux-x86-64.so.2: No such file or directory");
        var said = NativeLoader.explained(alpine);
        assertSame(alpine, said.getCause());
        for (String part : new String[] {"musl", "glibc 2.28", "ghcr.io/oliviadb/oliviadb", "ld-linux-x86-64.so.2"}) {
            assertTrue(said.getMessage().contains(part), said.getMessage());
        }
        var old = new UnsatisfiedLinkError("/lib64/ld-linux-x86-64.so.2: version GLIBC_2.35 not found");
        assertSame(old, NativeLoader.explained(old));
    }
}
