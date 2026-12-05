// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import com.oliviadb.dli.DliProgram;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records the writer's layout with every segment version the mapping writes: before each ISRT
 * or REPL the class's layout is given as the call site's layout ({@link
 * DliProgram#callLayout}, C ABI 16; spec {@code dli-programs.md} 3.5) with its {@link
 * SegmentLayout#registrationJson()} (its source, the class and its mapping as text, kept as
 * metadata) and the variant the object is. The layout is registered in the store's registry
 * (the same layout keeps its number) and the write records it, in process and through a DL/I
 * server alike. DL/I programs see the same segment bytes.
 */
public final class RegistryLayoutHook implements WriterLayoutHook {
    private final Map<String, Integer> numbers = new ConcurrentHashMap<>();

    @Override
    public void beforeWrite(DliProgram program, int pcb, String function, SegmentLayout layout, int variant) {
        int n = program.callLayout(pcb, layout.registrationJson(), variant == 0 ? -1 : variant);
        numbers.put(key(program, layout), n);
    }

    /**
     * The local number a layout got in the store a program wrote it to, once written (for tests
     * and diagnostics); -1 if not yet.
     */
    public int numberOf(DliProgram program, SegmentLayout layout) {
        return numbers.getOrDefault(key(program, layout), -1);
    }

    private static String key(DliProgram program, SegmentLayout layout) {
        return System.identityHashCode(program.system()) + "/" + layout.database() + "/" + layout.id() + "/"
                + layout.sourceName();
    }
}
