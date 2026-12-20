// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.Runtime;
import java.math.BigDecimal;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * The Java that {@code oliviadb codegen java --target plain} wrote from the DBD, PSB and
 * copybooks in {@code codegen-dli-input} (written for these tests; the core repository's test
 * checks that the command still writes exactly these files) compiles, and its records map the
 * bytes the copybooks define: PIC S9(11) COMP-3 is six packed bytes, PIC 9(9) nine zoned digits,
 * PIC S9(04) COMP a halfword, PIC S9(09) COMP a fullword, PIC S9(07)V99 COMP-3 five packed bytes
 * with two decimal places (Enterprise COBOL Language Reference, "USAGE clause"); the variant
 * fields of REDEFINES exist only when the discriminator has the mapped value.
 */
class DbdCodegenTest {
    static final Charset E = Charset.forName("IBM037");

    static byte[] e(String s) {
        return s.getBytes(E);
    }

    static byte[] hex(String s) {
        return HexFormat.of().parseHex(s);
    }

    static byte[] cat(byte[]... parts) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] p : parts) {
            o.writeBytes(p);
        }
        return o.toByteArray();
    }

    static byte[] pad(byte[] b, int n) {
        byte[] out = new byte[n];
        java.util.Arrays.fill(out, (byte) 0x40);
        System.arraycopy(b, 0, out, 0, b.length);
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void generatedRecordsCompileAndRoundTripTheCopybookBytes() throws Exception {
        Path src = Path.of(getClass().getResource("/codegen-dli/plain").toURI());
        Path out = Files.createTempDirectory("oliviadb-dbdgen");
        List<String> args =
                new ArrayList<>(List.of("-d", out.toString(), "-cp", System.getProperty("java.class.path")));
        // The checked-in files are *.java.txt: the build's formatters do not apply to generated text.
        try (Stream<Path> w = Files.walk(src)) {
            for (Path p : w.filter(p -> p.toString().endsWith(".java.txt")).toList()) {
                Path to =
                        out.resolve("src").resolve(src.relativize(p).toString().replaceAll("\\.txt$", ""));
                Files.createDirectories(to.getParent());
                Files.copy(p, to);
                args.add(to.toString());
            }
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(new String[0])));
        try (URLClassLoader cl = new URLClassLoader(
                new java.net.URL[] {out.toUri().toURL()}, getClass().getClassLoader())) {
            Class<? extends Record> sum = (Class<? extends Record>) cl.loadClass("com.example.auth.authdb.Autsum");
            SegmentMapper m = SegmentMapper.of(sum, Runtime.EBCDIC);
            assertEquals(60, m.length());
            assertEquals("ACCTID", m.keyField());
            // Account 12345678901, customer 42, status O, flags A1 B2 C3, limit 12345.67, count 7, total -100000.
            byte[] b = pad(
                    cat(
                            hex("1234567890" + "1C"),
                            e("000000042"),
                            e("O"),
                            e("A1B2C3"),
                            hex("001234567C"),
                            hex("0007"),
                            hex("FFFE7960")),
                    60);
            Record r = m.read(b);
            assertEquals(12345678901L, sum.getMethod("sumAcctId").invoke(r));
            assertEquals(42L, sum.getMethod("sumCustId").invoke(r));
            assertEquals("O", sum.getMethod("sumStatus").invoke(r));
            assertEquals("B2", sum.getMethod("sumFlag2").invoke(r));
            assertEquals(new BigDecimal("12345.67"), sum.getMethod("sumLimit").invoke(r));
            assertEquals(7L, sum.getMethod("sumCount").invoke(r));
            assertEquals(-100000L, sum.getMethod("sumTotal").invoke(r));
            assertEquals("O", sum.getField("SUM_OPEN").get(null));
            assertArrayEquals(b, m.write(r));

            Class<? extends Record> dtl = (Class<? extends Record>) cl.loadClass("com.example.auth.authdb.Autdtl");
            SegmentMapper d = SegmentMapper.of(dtl, Runtime.EBCDIC);
            assertEquals("AUTKEY", d.keyField());
            // Key = date 12345 (3 bytes) and time 093000 (5 bytes) as the DBD's 8 bytes; kind C selects the card parts.
            byte[] db = pad(
                    cat(
                            hex("12345C" + "000093000C"),
                            e("C"),
                            hex("000000525D"),
                            e("4111111122223333"),
                            e(String.format("%-30s", "CORNER SHOP"))),
                    80);
            Record dr = d.read(db);
            assertEquals(12345L, dtl.getMethod("dtlDate").invoke(dr));
            assertEquals(93000L, dtl.getMethod("dtlTime").invoke(dr));
            assertEquals(new BigDecimal("-5.25"), dtl.getMethod("dtlAmount").invoke(dr));
            assertEquals("411111", dtl.getMethod("dtlCardBin").invoke(dr));
            assertEquals("1122223333", dtl.getMethod("dtlCardRest").invoke(dr));
            assertArrayEquals(
                    hex("12345C000093000C"), (byte[]) dtl.getMethod("autkey").invoke(dr));
            assertArrayEquals(db, d.write(dr));
            // Another kind: the variant fields are not there.
            byte[] other = db.clone();
            System.arraycopy(e("A"), 0, other, 8, 1);
            Record dr2 = d.read(other);
            assertNull(dtl.getMethod("dtlCardBin").invoke(dr2));
            assertEquals("4111111122223333", dtl.getMethod("dtlCardText").invoke(dr2));

            // The PSB class: PROCOPT A is get, replace, insert, delete; GI get and insert; GRD get, replace, delete.
            Class<?> psb = cl.loadClass("com.example.auth.psb.Autupd");
            java.util.Map<String, java.util.Set<String>> ops = (java.util.Map<String, java.util.Set<String>>)
                    psb.getField("OPERATIONS").get(null);
            assertEquals(java.util.Set.of("get", "replace", "insert", "delete"), ops.get("AUTHDB.AUTSUM"));
            assertEquals(java.util.Set.of("get", "insert"), ops.get("AUTHDB.AUTDTL"));
            assertEquals(java.util.Set.of("get", "replace", "delete"), ops.get("AUTHDB.AUTNOTE"));
            assertEquals(
                    "GRD",
                    ((java.util.Map<String, String>) psb.getField("PROCOPT").get(null)).get("AUTHDB.AUTNOTE"));
            // The parent of a detail is the summary.
            assertEquals(sum, dtl.getAnnotation(Segment.class).parent());
        }
    }
}
