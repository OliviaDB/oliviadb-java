// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the Javadoc of {@link OliviaDbSystem} promises: one system serves programs scheduled on
 * several threads at once ({@code oliviadb_dli.h}, "Online use": each call holds the system's
 * lock for its duration; a program is used by one thread at a time). Each thread schedules programs
 * of its own and inserts roots of its own; afterwards every root is there once, with its bytes.
 */
class SharedSystemTest {
    static final int THREADS = 6;
    static final int ROOTS = 10;

    static String root(int t, int r) {
        return String.format("C%d%04dT%dR%-7dXXXX", t, r, t, r);
    }

    @Test
    void oneSystemServesProgramsOnManyThreads(@TempDir java.nio.file.Path dir) throws Exception {
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir)) {
            sys.define(BasicScenarioTest.DBD).define(BasicScenarioTest.PSBA);
            ExecutorService ex = Executors.newFixedThreadPool(THREADS);
            try {
                List<Future<?>> fs = new ArrayList<>();
                for (int t = 0; t < THREADS; t++) {
                    int tt = t;
                    fs.add(ex.submit(() -> {
                        for (int r = 0; r < ROOTS; r++) {
                            try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                                byte[] io = root(tt, r).getBytes(StandardCharsets.ISO_8859_1);
                                assertEquals(DliStatus.OK, p.pcb(1).call("ISRT", io, "CUST     "));
                            }
                        }
                        return null;
                    }));
                }
                for (Future<?> f : fs) {
                    f.get(120, TimeUnit.SECONDS);
                }
            } finally {
                ex.shutdownNow();
            }
            List<String> seen = new ArrayList<>();
            try (DliProgram p = sys.schedule("READPSB", Runtime.ASCII_BE)) {
                byte[] io = new byte[20];
                while (true) {
                    DliStatus st = p.pcb(1).call("GN", io, "CUST     ");
                    if ("GB".equals(st.code())) {
                        break;
                    }
                    assertTrue(st.ok(), st.code());
                    seen.add(new String(io, StandardCharsets.ISO_8859_1));
                }
            }
            List<String> want = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                for (int r = 0; r < ROOTS; r++) {
                    want.add(root(t, r));
                }
            }
            want.sort(null);
            assertEquals(want, seen, "the roots in key order, each once");
        }
    }
}
