// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The reference suites' call scripts executed through the Java DL/I API (JNI, C ABI), the
 * driver program's output rebuilt as the reference listing shows it, and compared line by
 * line with the reference runs' outputs ({@code OLIVIADB_IMS_REF}: {@code oracle/ims/suites},
 * {@code oracle/golden/ims}). Expected lines come from the reference runs only; the test
 * skips when they are not present.
 *
 * <p>The interpreter follows the driver's card format (its header in {@code DLIDR2.cbl}):
 * comment, P (PCB), C (function), S/T (SSA and continuation), D/H (I/O area text / hex),
 * Z (hex dump size), K (token), W (save area), X (execute, variants ' ', '1', '2', 'T',
 * 'S').
 */
class ReferenceSuiteTest {
    static final Path REF = System.getenv("OLIVIADB_IMS_REF") == null
                    || System.getenv("OLIVIADB_IMS_REF").isEmpty()
            ? null
            : Path.of(System.getenv("OLIVIADB_IMS_REF"));

    /** EBCDIC byte -> the text the reference listing shows for it (measured FTP translation). */
    static String[] view() throws IOException {
        String j = Files.readString(REF.resolve("tools/ref_ftp_xlate.json"));
        String[] v = new String[256];
        Matcher m =
                Pattern.compile("\"([0-9a-fA-F]{2})\"\\s*:\\s*\\[([^\\]]*)\\]").matcher(j);
        while (m.find()) {
            StringBuilder s = new StringBuilder();
            for (String n : m.group(2).split(",")) {
                if (!n.isBlank()) {
                    s.appendCodePoint(Integer.parseInt(n.trim()));
                }
            }
            v[Integer.parseInt(m.group(1), 16)] = s.toString();
        }
        return v;
    }

    static List<String> golden(String suite, String step) throws IOException {
        String j = Files.readString(REF.resolve("oracle/golden/ims/" + suite + ".json"), StandardCharsets.UTF_8);
        int at = j.indexOf("\"" + step + "\": {");
        int s0 = j.indexOf("\"sysout\": [", at) + 11;
        int s1 = j.indexOf("\n   ]", s0);
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(j.substring(s0, s1));
        while (m.find()) {
            out.add(unescape(m.group(1)));
        }
        return out;
    }

    @SuppressWarnings("checkstyle:ModifiedControlVariable") // a scanner steps over escapes
    static String unescape(String s) {
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                o.append(c);
                continue;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 'u' -> {
                    o.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                case 'n' -> o.append('\n');
                case 't' -> o.append('\t');
                default -> o.append(n);
            }
        }
        return o.toString();
    }

    static boolean pyspace(char c) {
        return Character.isWhitespace(c) || (c >= '\u001c' && c <= '\u001f') || c == '\u0085' || c == '\u00a0';
    }

    /**
     * How a printed line reads in the reference outputs: data bytes the transfer turned into
     * line ends split it (the outputs were split with Python's line boundaries); each
     * continuation loses its first character (the listing's carriage control column),
     * trailing blanks were cut and blank continuations dropped.
     */
    @SuppressWarnings("checkstyle:ModifiedControlVariable") // a scanner steps over escapes
    static List<String> listing(String t) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\r') {
                if (i + 1 < t.length() && t.charAt(i + 1) == '\n') {
                    i++;
                }
                parts.add(cur.toString());
                cur.setLength(0);
            } else if ("\n\u000b\u000c\u001c\u001d\u001e\u0085\u2028\u2029".indexOf(c) >= 0) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        List<String> v = new ArrayList<>();
        v.add(parts.get(0));
        for (int k = 1; k < parts.size(); k++) {
            String p = parts.get(k);
            if (!p.isEmpty()) {
                p = p.substring(1);
            }
            int e = p.length();
            while (e > 0 && pyspace(p.charAt(e - 1))) {
                e--;
            }
            p = p.substring(0, e);
            int b = 0;
            while (b < p.length() && pyspace(p.charAt(b))) {
                b++;
            }
            if (b < p.length()) {
                v.add(p);
            }
        }
        return v;
    }

    /** DBD access methods of the enterprise extensions (Fast Path, HALDB). */
    static final Pattern EXT_ACCESS = Pattern.compile("ACCESS=\\(?(DEDB|MSDB|PHDAM|PHIDAM|PSINDEX)\\b");

    /**
     * Whether a suite needs an extension of the enterprise library: HALDB partitions or
     * control statements, or a Fast Path or HALDB database among its DBDs.
     */
    static boolean needsExtension(Path dir, String cfg, Map<String, String> control) throws IOException {
        if (cfg.contains("\"parts\"") || control.values().stream().anyMatch(s -> !s.isBlank())) {
            return true;
        }
        try (var files = Files.list(dir)) {
            for (Path p : files.filter(p -> p.toString().toLowerCase().endsWith(".dbd"))
                    .toList()) {
                if (EXT_ACCESS
                        .matcher(Files.readString(p, StandardCharsets.ISO_8859_1))
                        .find()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A refusal of the core library for a function or database of an extension it lacks. */
    static boolean missingExtension(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            String m = String.valueOf(c.getMessage());
            if (m.contains("Enterprise DL/I library") || m.contains("extension, which is not registered")) {
                return true;
            }
        }
        return false;
    }

    static void suite(String name, Map<String, String> control) throws IOException {
        if (REF == null) {
            return;
        }
        Path dir = REF.resolve("oracle/ims/suites/" + name);
        if (!Files.exists(REF.resolve("oracle/golden/ims/" + name + ".json"))) {
            return;
        }
        String cfg = Files.readString(dir.resolve("suite.json"));
        if (!needsExtension(dir, cfg, control)) {
            compare(name, dir, cfg, control);
            return;
        }
        // Such a suite runs only with the enterprise JNI library (OLIVIADB_JNI_LIB naming
        // liboliviadb_dli_jni_enterprise); with the core library it is skipped, and reported
        // as skipped, unless the enterprise library is expected (OLIVIADB_ENTERPRISE=1) and
        // the reference runs are required (OLIVIADB_REQUIRE_REF=1): then it fails.
        try {
            compare(name, dir, cfg, control);
        } catch (RuntimeException e) {
            if (!missingExtension(e)) {
                throw e;
            }
            String why = name + " needs the enterprise DL/I library (Fast Path or HALDB): " + e.getMessage();
            if ("1".equals(System.getenv("OLIVIADB_REQUIRE_REF")) && "1".equals(System.getenv("OLIVIADB_ENTERPRISE"))) {
                fail(why);
            }
            System.err.println("SKIPPED " + why);
            Assumptions.abort(why);
        }
    }

    static void compare(String name, Path dir, String cfg, Map<String, String> control) throws IOException {
        String[] v = view();
        Path tmp = Files.createTempDirectory("oliviadb-java-ref-" + name);
        try (OliviaDbSystem sys = OliviaDbSystem.open(tmp, false)) {
            // The reference DBDs name the reference system's randomizing module (DFSHDC40), which
            // OliviaDB does not include: the runner chooses OliviaDB's own (OLVHASH1) for every
            // module, as the core's reference drivers do; without it such a database is refused.
            sys.registerOlvhash1("*");
            sys.loadLibrary(dir);
            Matcher hp = Pattern.compile("\"(\\w+)\": \\{\\s*\"parts\": \\[(.*?)\\]\\s*\\}", Pattern.DOTALL)
                    .matcher(cfg);
            StringBuilder dbrc = new StringBuilder();
            while (hp.find()) {
                dbrc.append("INIT.DB DBD(").append(hp.group(1)).append(") TYPHALDB\n");
                Matcher pm =
                        Pattern.compile("\\[\\s*\"(\\w+)\",\\s*\"([^\"]*)\"").matcher(hp.group(2));
                while (pm.find()) {
                    dbrc.append("INIT.PART DBD(")
                            .append(hp.group(1))
                            .append(") PART(")
                            .append(pm.group(1))
                            .append(") KEYSTRNG(")
                            .append(pm.group(2))
                            .append(")\n");
                }
            }
            if (dbrc.length() > 0) {
                sys.definePartitions(dbrc.toString(), Runtime.EBCDIC);
            }
            Matcher sm = Pattern.compile("\"name\": \"(\\w+)\",\\s*\"psb\": \"(\\w+)\",\\s*\"script\": \"([\\w.]+)\"")
                    .matcher(cfg);
            int checked = 0;
            while (sm.find()) {
                String step = sm.group(1);
                // Only a step with HALDB control statements sets them (the core library
                // refuses the call).
                if (!control.getOrDefault(step, "").isBlank()) {
                    sys.haldbControl(control.get(step));
                }
                List<String> got = new ArrayList<>();
                int next = cfg.indexOf("\"name\":", sm.end());
                String rest = cfg.substring(sm.end(), next < 0 ? cfg.length() : next);
                boolean bko = rest.matches("(?s).*\"bko\":\\s*\"Y\".*");
                boolean diskLog = rest.contains("\"log\":");
                for (String l : ScriptDriver.run(
                        sys, sm.group(2), Files.readString(dir.resolve(sm.group(3))), v, bko, diskLog)) {
                    for (String part : listing(l)) {
                        // A DISPLAY longer than the print line (120 characters) goes on in the next.
                        for (int i = 0; i < part.length(); i += 120) {
                            got.add(part.substring(i, Math.min(part.length(), i + 120)));
                        }
                        if (part.isEmpty()) {
                            got.add(part);
                        }
                    }
                }
                List<String> want = golden(name, step);
                for (int i = 0; i < Math.max(got.size(), want.size()); i++) {
                    String g = i < got.size() ? got.get(i) : "<none>";
                    String w = i < want.size() ? want.get(i) : "<none>";
                    assertEquals(w, g, name + "/" + step + " line " + (i + 1));
                }
                checked += want.size();
            }
            assertTrue(checked > 0, name + ": no step compared");
            System.err.println(name + ": " + checked + " reference lines identical through the Java DL/I API");
        }
    }

    @Test
    void unloadSuite() throws IOException {
        suite("ul1", Map.of());
    }

    @Test
    void commandCodes() throws IOException {
        suite("cmd", Map.of());
    }

    @Test
    void fieldSensitivity() throws IOException {
        suite("fld", Map.of());
    }

    @Test
    void checkpoints() throws IOException {
        suite("ckp", new TreeMap<>());
    }

    /** Which suites need the enterprise library, and how its absence is recognised. */
    @Test
    void extensionSuitesAreRecognised() throws IOException {
        Path d = Files.createTempDirectory("oliviadb-java-ext");
        Files.writeString(d.resolve("A.dbd"), "         DBD   NAME=A,ACCESS=(HIDAM,VSAM)\n");
        assertFalse(needsExtension(d, "{\"steps\": []}", Map.of()));
        assertTrue(needsExtension(d, "{\"steps\": []}", Map.of("S1", "HALDB PCB=(1,P1)")));
        assertTrue(needsExtension(d, "{\"haldb\": {\"P\": {\"parts\": []}}}", Map.of()));
        Files.writeString(d.resolve("B.dbd"), "         DBD   NAME=B,ACCESS=PHIDAM\n");
        assertTrue(needsExtension(d, "{}", Map.of()));
        assertTrue(
                missingExtension(
                        new IllegalStateException(
                                "HALDB control statements: oliviadb_set_haldb_control: HALDB is not part of this library (it needs the OliviaDB Enterprise DL/I library)")));
        assertFalse(missingExtension(new IllegalStateException("schedule P: PSB not found")));
    }
}
