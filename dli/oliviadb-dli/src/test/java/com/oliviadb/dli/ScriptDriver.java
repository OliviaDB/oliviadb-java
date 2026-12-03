// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The reference suites' call driver (DLIDR2) through the Java DL/I API, for the tests of
 * this module and of the modules that build a database the way a suite's step does (the
 * test jar of this module). The card format is in {@link ReferenceSuiteTest}.
 */
public final class ScriptDriver {
    private ScriptDriver() {}

    /** Run a step for its effect on the databases (a LOAD step), its listing discarded. */
    public static void load(OliviaDbSystem sys, String psb, String script) {
        String[] v = new String[256];
        Arrays.fill(v, "?");
        List<String> out = run(sys, psb, script, v, false, false);
        String last = out.isEmpty() ? "" : out.get(out.size() - 1);
        if (!last.startsWith("DLIDR2 CALLS")) {
            throw new IllegalStateException(psb + ": the step ended abnormally: " + last);
        }
    }

    public static String show(String[] v, byte[] b, int off, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = off; i < off + len; i++) {
            s.append(v[b[i] & 0xFF]);
        }
        return s.toString();
    }

    /**
     * One step of the driver: the call script {@code script} run under PSB {@code psb}; the
     * lines it prints, with EBCDIC bytes shown through {@code v} (256 strings).
     */
    public static List<String> run(
            OliviaDbSystem sys, String psb, String script, String[] v, boolean bko, boolean diskLog) {
        Runtime rt = Runtime.EBCDIC;
        List<String> out = new ArrayList<>();
        int calls = 0;
        byte[] func = "    ".getBytes(rt.charset);
        byte[][] ssas = new byte[6][210];
        int nssa = 0;
        int ncont = 0;
        int ioat = 0;
        int hexn = 0;
        int pcbno = 1;
        byte[] io = new byte[600];
        byte[] save = " ".repeat(40).getBytes(rt.charset);
        byte[] token = "    ".getBytes(rt.charset);
        Arrays.fill(io, (byte) 0x40);
        // Each step with its BKO= and log (dynamic backout needs both; BKO=N is the default).
        try (DliProgram prog = sys.scheduleBatch(psb, rt, bko, diskLog)) {
            for (String raw : script.split("\n", -1)) {
                if (raw.isEmpty()) {
                    continue;
                }
                String card = String.format("%-80s", raw.length() > 80 ? raw.substring(0, 80) : raw);
                char kind = card.charAt(0);
                char var = card.charAt(1);
                String text = card.substring(2, 72);
                byte[] te = text.getBytes(rt.charset);
                switch (kind) {
                    case '*' -> out.add(card.substring(0, 72).stripTrailing());
                    case 'P' -> pcbno = Integer.parseInt(text.substring(0, 2).trim());
                    case 'C' -> {
                        func = Arrays.copyOf(te, 4);
                        nssa = 0;
                        ioat = 0;
                        for (byte[] s : ssas) {
                            Arrays.fill(s, (byte) 0x40);
                        }
                        Arrays.fill(io, (byte) 0x40);
                    }
                    case 'S' -> {
                        nssa++;
                        ncont = 0;
                        byte[] s = ssas[Math.min(nssa, 6) - 1];
                        Arrays.fill(s, (byte) 0x40);
                        System.arraycopy(te, 0, s, 0, 70);
                    }
                    case 'T' -> {
                        ncont++;
                        int at = ncont * 70;
                        if (at + 70 <= 210) {
                            System.arraycopy(te, 0, ssas[Math.max(Math.min(nssa, 6), 1) - 1], at, 70);
                        }
                    }
                    case 'D' -> {
                        int end = Math.min(ioat + 70, 600);
                        System.arraycopy(te, 0, io, ioat, end - ioat);
                        ioat += 70;
                    }
                    case 'H' -> {
                        for (int i = 0; i < 69 && text.charAt(i) != ' '; i += 2) {
                            if (ioat < 600) {
                                io[ioat] = (byte) Integer.parseInt(text.substring(i, i + 2), 16);
                            }
                            ioat++;
                        }
                    }
                    case 'W' -> save = Arrays.copyOf(te, 40);
                    case 'K' -> token = Arrays.copyOf(te, 4);
                    case 'Z' -> hexn = Integer.parseInt(text.substring(0, 3).trim());
                    case 'X' -> {
                        calls++;
                        String f = new String(func, rt.charset);
                        Pcb pcb = pcbno == 0 ? prog.ioPcb() : prog.pcb(pcbno);
                        byte[][] ss = Arrays.copyOf(ssas, Math.min(nssa, 6));
                        try {
                            if (pcbno == 0) {
                                byte[] iolen = {0, 0, 2, 0x58};
                                byte[] svlen = {0, 0, 0, 40};
                                switch (var) {
                                    case '1', '2' -> pcb.callArgs(f);
                                    case 'T' -> pcb.callArgs(f, io, token);
                                    case 'S' -> pcb.callArgs(f, iolen, io, svlen, save);
                                    default -> pcb.callArgs(f, io);
                                }
                                out.add(f + " [" + show(v, pcb.mask, 10, 2) + "] IOPCB SAVE [" + show(v, save, 0, 40)
                                        + "]");
                            } else {
                                switch (var) {
                                    case '2' -> pcb.callArgs(f);
                                    case 'T' -> pcb.callArgs(f, io, token);
                                    default -> pcb.call(f, io, ss);
                                }
                                byte[] p = pcb.mask;
                                int kl = java.nio.ByteBuffer.wrap(p, 28, 4).getInt();
                                int klc = Math.max(0, Math.min(kl, 40));
                                String lvl = show(v, new byte[] {p[8], (byte) (p[9] | 0xF0)}, 0, 2);
                                out.add(String.format(
                                                "%s [%s] %s %s %02d [%s]",
                                                f,
                                                show(v, p, 10, 2),
                                                show(v, p, 20, 8),
                                                lvl,
                                                Math.floorMod(kl, 100),
                                                show(v, p, 36, klc))
                                        .stripTrailing());
                            }
                            out.add(("     [" + show(v, io, 0, 60) + "]").stripTrailing());
                            for (int i = 60; i <= 540; i += 60) {
                                boolean any = false;
                                for (int k = i; k < 600; k++) {
                                    if (io[k] != 0x40) {
                                        any = true;
                                    }
                                }
                                if (any) {
                                    out.add(String.format("  %03d[%s]", i, show(v, io, i, 60))
                                            .stripTrailing());
                                }
                            }
                            if (hexn > 0) {
                                StringBuilder hx = new StringBuilder("     X");
                                for (int i = 0; i < Math.min(hexn, 60); i++) {
                                    hx.append(String.format("%02X", io[i] & 0xFF));
                                }
                                out.add(hx.toString());
                                if (pcbno > 0) {
                                    byte[] p = pcb.mask;
                                    int kl = java.nio.ByteBuffer.wrap(p, 28, 4).getInt();
                                    if (kl > 0) {
                                        StringBuilder k = new StringBuilder("     K");
                                        for (int i = 0; i < Math.min(kl, 40); i++) {
                                            k.append(String.format("%02X", p[36 + i] & 0xFF));
                                        }
                                        out.add(k.toString());
                                    }
                                }
                            }
                        } catch (DliException.DliAbendException e) {
                            prog.abort();
                            return out;
                        }
                    }
                    default -> {}
                }
            }
        }
        out.add(String.format("DLIDR2 CALLS %04d", calls));
        return out;
    }
}
