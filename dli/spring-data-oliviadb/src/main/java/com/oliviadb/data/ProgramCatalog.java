// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * The application's program specification, generated from its mapping: the PCBs the
 * repositories and the template need (per aggregate a PCB for navigation and one for
 * updates by key; per secondary index a PCB with PROCSEQ; per projection a PCB with field
 * sensitivity), as two PSBs with the same PCBs: {@code <prefix>A} for read-write units of
 * work (PROCOPT=A, projections G) and {@code <prefix>G} for read-only ones (PROCOPT=G
 * everywhere). Registration ends when the application context has started (or at the first
 * program): the PSBs are then defined and scheduled once to check them against the DBDs.
 */
public final class ProgramCatalog implements SmartInitializingSingleton {
    /** A sensitive segment. */
    public record Senseg(String name, String parent) {}

    /** A sensitive field and its place (1-based) in the view. */
    public record Senfld(String name, int start) {}

    /**
     * One database PCB: database, sensitive segments (root first, each after its parent),
     * secondary processing sequence (or null), the root's sensitive fields (empty: the whole
     * segment), whether it is read only in both PSBs, key feedback length, and a role that
     * keeps PCBs of the same shape apart.
     */
    public record PcbSpec(
            String dbd,
            List<Senseg> sensegs,
            String procseq,
            List<Senfld> rootFields,
            boolean readOnly,
            int keylen,
            String role) {}

    private final OliviaDbSystem sys;
    private final Runtime rt;
    private final String prefix;
    private final List<PcbSpec> pcbs = new ArrayList<>();
    private boolean frozen;

    /** Creates a catalog generating and caching PSBs prefixed with {@code prefix} (1 to 7 IMS name characters) on {@code sys}. */
    public ProgramCatalog(OliviaDbSystem sys, Runtime rt, String prefix) {
        if (prefix.isEmpty() || prefix.length() > 7 || !prefix.matches("[A-Z@#$][A-Z0-9@#$]*")) {
            throw new IllegalArgumentException(
                    "oliviadb.data.psb-prefix: 1 to 7 characters A-Z, 0-9, @, #, $ (starting with a letter): "
                            + prefix);
        }
        this.sys = sys;
        this.rt = rt;
        this.prefix = prefix;
    }

    /** The PCB's number (1-based) in both PSBs; the same spec gives the same number. */
    public synchronized int pcb(PcbSpec spec) {
        int i = pcbs.indexOf(spec);
        if (i >= 0) {
            return i + 1;
        }
        if (frozen) {
            throw new IllegalStateException(
                    "the OliviaDB program was generated when the application started; " + spec.role() + " on "
                            + spec.dbd()
                            + " was asked for later: register the segment type (a repository, or OliviaDbTemplate.register) before the context starts");
        }
        pcbs.add(spec);
        return pcbs.size();
    }

    /** The PSB name for read-only or read-write work; generates the PSBs at the first call. */
    public String psb(boolean readOnly) {
        freeze();
        return prefix + (readOnly ? "G" : "A");
    }

    @Override
    public void afterSingletonsInstantiated() {
        synchronized (this) {
            if (pcbs.isEmpty()) {
                return;
            }
        }
        freeze();
    }

    synchronized void freeze() {
        if (frozen) {
            return;
        }
        if (pcbs.isEmpty()) {
            throw new IllegalStateException(
                    "no segment types are registered: there is no OliviaDB program to generate");
        }
        frozen = true;
        for (boolean ro : new boolean[] {false, true}) {
            String name = prefix + (ro ? "G" : "A");
            String src = source(ro);
            try {
                sys.define(src);
                // Scheduling checks the PCBs against the DBDs (segments, fields, indexes).
                try (DliProgram p = sys.schedule(name, rt)) {
                    p.pcbCount();
                }
            } catch (RuntimeException e) {
                throw new IllegalStateException(
                        "the generated program " + name + " was refused: " + e.getMessage() + "\n" + src, e);
            }
        }
    }

    /** The PSBGEN source of the read-only or the read-write PSB. */
    public synchronized String source(boolean readOnly) {
        StringBuilder b = new StringBuilder();
        for (PcbSpec p : pcbs) {
            String procopt = readOnly || p.readOnly() ? "G" : "A";
            b.append(line(
                    "PCB",
                    "TYPE=DB,DBDNAME=" + p.dbd() + ",PROCOPT=" + procopt + ",KEYLEN=" + p.keylen()
                            + (p.procseq() == null ? "" : ",PROCSEQ=" + p.procseq())));
            boolean first = true;
            for (Senseg s : p.sensegs()) {
                b.append(line("SENSEG", "NAME=" + s.name() + ",PARENT=" + (s.parent() == null ? "0" : s.parent())));
                if (first) {
                    for (Senfld f : p.rootFields()) {
                        b.append(line("SENFLD", "NAME=" + f.name() + ",START=" + f.start()));
                    }
                    first = false;
                }
            }
        }
        b.append(line("PSBGEN", "LANG=COBOL,PSBNAME=" + prefix + (readOnly ? "G" : "A")));
        b.append(line("END", ""));
        return b.toString();
    }

    /** One statement in columns 10 (operation) and 16 (operands), continued after column 71 if longer. */
    private static String line(String op, String operands) {
        String head = String.format("%-9s%-6s", "", op + " ");
        String s = head + operands;
        if (s.length() <= 71) {
            return s.stripTrailing() + "\n";
        }
        // Break after a comma before column 72; X in column 72; go on in column 16.
        StringBuilder b = new StringBuilder();
        while (s.length() > 71) {
            int cut = s.lastIndexOf(',', 70) + 1;
            b.append(String.format("%-71sX%n", s.substring(0, cut)));
            s = " ".repeat(15) + s.substring(cut);
        }
        return b.append(s).append('\n').toString();
    }
}
