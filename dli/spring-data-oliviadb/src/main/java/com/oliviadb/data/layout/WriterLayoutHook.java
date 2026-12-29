// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import com.oliviadb.dli.DliProgram;

/**
 * Told the layout of every segment the mapping writes, just before the ISRT or REPL call
 * that writes it, with the variant the written object is. This is the one place where the
 * writer's layout id (and variant) is recorded with the stored segment version, outside
 * the segment bytes ({@code spec/schema.md} 4.3): {@link RegistryLayoutHook} does that and
 * is always installed by the auto-configuration; hooks of the application run after it.
 */
@FunctionalInterface
public interface WriterLayoutHook {
    /** No-op hook that performs nothing before DL/I writes. */
    WriterLayoutHook NONE = (program, pcb, function, layout, variant) -> {};

    /**
     * Invoked immediately before a DL/I write call ({@code ISRT} or {@code REPL}).
     *
     * @param program the program making the call
     * @param pcb the database PCB (1-based)
     * @param function "ISRT" or "REPL"
     * @param layout the layout the segment bytes were written with
     * @param variant the layout's variant the bytes select (1-based), 0 for none
     */
    void beforeWrite(DliProgram program, int pcb, String function, SegmentLayout layout, int variant);

    /** Several hooks, called in order. */
    static WriterLayoutHook all(java.util.List<WriterLayoutHook> hooks) {
        java.util.List<WriterLayoutHook> hs = java.util.List.copyOf(hooks);
        return (program, pcb, function, layout, variant) -> {
            for (WriterLayoutHook h : hs) {
                h.beforeWrite(program, pcb, function, layout, variant);
            }
        };
    }
}
