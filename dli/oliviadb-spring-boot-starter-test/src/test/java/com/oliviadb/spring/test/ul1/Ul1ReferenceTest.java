// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.test.ul1;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.Pcb;
import com.oliviadb.spring.DliTemplate;
import com.oliviadb.spring.test.OliviaDbTest;
import com.oliviadb.spring.test.ul1.Ul1App.Acct;
import com.oliviadb.spring.test.ul1.Ul1App.Cust;
import com.oliviadb.spring.test.ul1.Ul1App.Customers;
import com.oliviadb.spring.test.ul1.Ul1App.Txn;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * The ul1 reference suite's load and read as repository calls: customers, accounts and
 * transactions saved through the repository, then the database read in hierarchic
 * sequence; every segment is byte for byte the I/O area the reference run's READ step
 * printed, and the repository's reads give back the records (reference outputs from
 * {@code OLIVIADB_IMS_REF}).
 */
@OliviaDbTest
@EnabledIfEnvironmentVariable(named = "OLIVIADB_IMS_REF", matches = ".+")
@TestPropertySource(properties = "oliviadb.library=file:${OLIVIADB_IMS_REF}/oracle/ims/suites/ul1/")
class Ul1ReferenceTest {
    @Autowired
    Customers customers;

    @Autowired
    DliTemplate template;

    /** (segment, bytes) of the READ step's first pass, from the reference output. */
    static List<Object[]> referenceRead() throws IOException {
        String j = Files.readString(Path.of(System.getenv("OLIVIADB_IMS_REF"), "oracle/golden/ims/ul1.json"));
        String read = j.substring(j.indexOf("\"READ\""));
        Matcher m =
                Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(read.substring(read.indexOf("\"sysout\"") + 9));
        List<Object[]> out = new ArrayList<>();
        String seg = null;
        while (m.find()) {
            String l = m.group(1);
            if (l.startsWith("DLIDR2 CALLS") || l.startsWith("GN   [GB]")) {
                break;
            }
            if (l.startsWith("GN   [")) {
                seg = l.substring(10, 18).trim();
            } else if (l.startsWith("     X") && seg != null) {
                out.add(new Object[] {seg, HexFormat.of().parseHex(l.substring(6))});
                seg = null;
            }
        }
        return out;
    }

    @Test
    void loadAndReadAsRepositoryCalls() throws IOException {
        customers.save(new Cust("C00001", "ALICE"));
        customers.insertChild(List.of("C00001"), new Acct("A001", new BigDecimal("1250.00")));
        for (String t : new String[] {"20260101TXN1", "20260102TXN2", "20260102TXN3"}) {
            customers.insertChild(List.of("C00001", "A001"), new Txn(t.substring(0, 8), t.substring(8)));
        }
        customers.insertChild(List.of("C00001"), new Acct("A002", new BigDecimal("-5.00")));
        customers.save(new Cust("C00002", "BOB"));
        customers.insertChild(List.of("C00002"), new Acct("A003", new BigDecimal("0.00")));
        customers.insertChild(List.of("C00002", "A003"), new Txn("20260105", "TXN4"));
        customers.save(new Cust("C00003", "CAROL"));

        // The suite's NOTE segments are not mapped here: the comparison skips them.
        List<String> mapped = List.of("CUST", "ACCT", "TXN");
        List<byte[]> want = new ArrayList<>();
        for (Object[] w : referenceRead()) {
            if (mapped.contains((String) w[0])) {
                want.add((byte[]) w[1]);
            }
        }
        List<byte[]> got = template.execute("UL1PSBA", p -> {
            Pcb pcb = p.pcb(1);
            List<byte[]> out = new ArrayList<>();
            byte[] io = new byte[pcb.ioSize()];
            DliStatus st = pcb.call("GU", io, "CUST     ");
            while (st.ok() || "GA".equals(st.code()) || "GK".equals(st.code())) {
                int len = switch (pcb.segmentName()) {
                    case "CUST" -> 20;
                    case "ACCT" -> 16;
                    default -> 12;
                };
                out.add(Arrays.copyOf(io, len));
                io = new byte[pcb.ioSize()];
                st = pcb.call("GN", io);
            }
            assertEquals("GB", st.code());
            return out;
        });
        assertEquals(want.size(), got.size());
        for (int i = 0; i < want.size(); i++) {
            assertArrayEquals(Arrays.copyOf(want.get(i), got.get(i).length), got.get(i), "segment " + (i + 1));
        }
        assertEquals(
                List.of(new Acct("A001", new BigDecimal("1250.00")), new Acct("A002", new BigDecimal("-5.00"))),
                customers.findChildren(List.of("C00001"), Acct.class));
        assertEquals(
                3, customers.findChildren(List.of("C00001", "A001"), Txn.class).size());
        assertEquals(3, customers.count());
    }
}
