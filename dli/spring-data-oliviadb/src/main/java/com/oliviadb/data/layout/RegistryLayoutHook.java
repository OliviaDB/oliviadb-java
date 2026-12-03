// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records the writer's layout with every segment version the mapping writes: the class's
 * layout is registered in the store's layout registry at its first write (its
 * {@link SegmentLayout#registrationJson()}: the source is kept as metadata) and its local
 * number, with the variant the object is, is set for the call that writes it
 * ({@code DliProgram.writeLayout}). DL/I programs see the same segment bytes.
 */
public final class RegistryLayoutHook implements WriterLayoutHook {
    private final Map<String, Integer> numbers = new ConcurrentHashMap<>();

    @Override
    public void beforeWrite(DliProgram program, int pcb, String function, SegmentLayout layout, int variant) {
        OliviaDbSystem sys = program.system();
        String k =
                System.identityHashCode(sys) + "/" + layout.database() + "/" + layout.id() + "/" + layout.sourceName();
        int n = numbers.computeIfAbsent(k, x -> sys.registerLayout(layout.database(), layout.registrationJson()));
        program.writeLayout(layout.nodeType(), n, variant == 0 ? -1 : variant);
    }

    /** The local number a layout got, once written (for tests and diagnostics); -1 if not yet. */
    public int numberOf(OliviaDbSystem sys, SegmentLayout layout) {
        return numbers.getOrDefault(
                System.identityHashCode(sys) + "/" + layout.database() + "/" + layout.id() + "/" + layout.sourceName(),
                -1);
    }
}
