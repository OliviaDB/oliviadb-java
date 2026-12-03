// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.codegen.Generator;
import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * Records generated from a semantic catalog ({@code custdb-catalog.json}: oliviadb-catalog's
 * output for two COBOL programs and copybooks written for its own tests, CUSTREC with a
 * REDEFINES by customer type and ACCTREC with 88-level statuses) compile, and map the
 * bytes the copybooks define: PIC S9(7)V99 COMP-3 is five packed bytes with two decimal
 * places, PIC 9(8) eight zoned digits, PIC S9(4) COMP a halfword (Enterprise COBOL
 * Language Reference, "USAGE clause"); a variant's fields exist only under its type.
 */
class GeneratorTest {
    static final Charset E = Charset.forName("IBM037");

    static byte[] e(String s) {
        return s.getBytes(E);
    }

    static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void generatedRecordsMapTheCopybookLayout() throws Exception {
        Generator g = new Generator("com.example.gen");
        g.generate(new ObjectMapper().readTree(getClass().getResourceAsStream("/custdb-catalog.json")));
        assertEquals(
                List.of("com/example/gen/custdb/Cust.java", "com/example/gen/custdb/Acct.java"),
                List.copyOf(g.files().keySet()));
        String cust = g.files().get("com/example/gen/custdb/Cust.java");
        assertTrue(
                cust.contains("@Key(\"CUSTNO\") @Field(name = \"CUST-NO\", offset = 0, length = 6) String custNo"),
                cust);
        assertTrue(
                cust.contains(
                        "@When(field = \"CUST-TYPE\", values = {\"C\"}) @Field(name = \"CUST-REGNO\", offset = 27, length = 5, type = FieldType.PACKED) Long custRegno"),
                cust);
        assertTrue(cust.contains("public static final String CUST_IS_PERSON = \"P\";"), cust);

        Path dir = Files.createTempDirectory("oliviadb-gen");
        List<Path> srcs = g.write(dir.resolve("src"));
        Path out = Files.createDirectories(dir.resolve("classes"));
        var javac = ToolProvider.getSystemJavaCompiler();
        String cp = System.getProperty("java.class.path");
        List<String> args = new java.util.ArrayList<>(List.of("-d", out.toString(), "-cp", cp));
        srcs.forEach(p -> args.add(p.toString()));
        assertEquals(0, javac.run(null, null, null, args.toArray(new String[0])));
        try (URLClassLoader cl = new URLClassLoader(
                new java.net.URL[] {out.toUri().toURL()}, getClass().getClassLoader())) {
            Class<? extends Record> c = (Class<? extends Record>) cl.loadClass("com.example.gen.custdb.Cust");
            SegmentMapper m = SegmentMapper.of(c, Runtime.EBCDIC);
            assertEquals(44, m.length());
            assertEquals("CUSTNO", m.keyField());
            Constructor<?> k = c.getDeclaredConstructors()[0];
            // custNo, custType, custName, custDetail, custBirth, custGender, custRegno, custStaff, custBal
            Record person = (Record)
                    k.newInstance("C00001", "P", "ANN", null, 19800101L, "F", null, null, new BigDecimal("12.50"));
            byte[] pb = cat(
                    e("C00001P"),
                    e(String.format("%-20s", "ANN")),
                    e("19800101F   "),
                    HexFormat.of().parseHex("000001250C"));
            assertArrayEquals(pb, m.write(person));
            Record pr = m.read(pb);
            // The redefined item reads its own bytes as well (CUST-DETAIL over the variant).
            assertEquals("19800101F", c.getMethod("custDetail").invoke(pr));
            assertEquals(19800101L, c.getMethod("custBirth").invoke(pr));
            assertEquals(new BigDecimal("12.50"), c.getMethod("custBal").invoke(pr));
            assertNull(c.getMethod("custRegno").invoke(pr));
            assertArrayEquals(pb, m.write(pr));
            Record company = (Record)
                    k.newInstance("C00002", "C", "ACME", null, null, null, 123456789L, 250L, new BigDecimal("-7.05"));
            byte[] cb = cat(
                    e("C00002C"),
                    e(String.format("%-20s", "ACME")),
                    HexFormat.of().parseHex("123456789C00FA"),
                    e("     "),
                    HexFormat.of().parseHex("000000705D"));
            assertArrayEquals(cb, m.write(company));
            Record back = m.read(cb);
            assertEquals(123456789L, c.getMethod("custRegno").invoke(back));
            assertNull(c.getMethod("custBirth").invoke(back), "a person's field under a company");
            // A variant field set under the other type is refused.
            Record wrong =
                    (Record) k.newInstance("C00003", "C", "X", null, 19800101L, null, null, null, BigDecimal.ZERO);
            assertThrows(CodecException.class, () -> m.write(wrong));
        }
    }
}
