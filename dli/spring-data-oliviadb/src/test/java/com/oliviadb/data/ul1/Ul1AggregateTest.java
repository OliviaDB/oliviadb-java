// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.ul1;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.test.Calls;
import com.oliviadb.data.ul1.Ul1App.Acct;
import com.oliviadb.data.ul1.Ul1App.Cust;
import com.oliviadb.data.ul1.Ul1App.Customers;
import com.oliviadb.data.ul1.Ul1App.Txn;
import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Pcb;
import com.oliviadb.dli.mapping.Codecs;
import com.oliviadb.spring.DliTemplate;
import com.oliviadb.spring.test.OliviaDbTest;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ul1 reference suite's load as aggregate inserts: the customers, accounts and
 * transactions of the suite's LOAD script, built into aggregates and inserted through the
 * repository; the database read in hierarchic sequence (with the suite's own PSB) is byte for
 * byte the I/O areas the reference run's READ step printed. Then the aggregates read back
 * lazily with nested loops: the same values, one DL/I call per segment and per collection
 * end. Script and reference output from {@code OLIVIADB_IMS_REF}.
 */
@OliviaDbTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "OLIVIADB_IMS_REF", matches = ".+")
@TestPropertySource(properties = "oliviadb.library=file:${OLIVIADB_IMS_REF}/oracle/ims/suites/ul1/")
class Ul1AggregateTest {
    static final Charset EBCDIC = Charset.forName("IBM037");

    @Autowired
    Customers customers;

    @Autowired
    DliTemplate dli;

    @Autowired
    OliviaDbSystem sys;

    @AfterEach
    void clean() {
        sys.observe(null);
        customers.deleteAll();
    }

    /** (segment, bytes) of each ISRT of the suite's LOAD script, in order. */
    static List<Object[]> loadScript() throws IOException {
        List<Object[]> out = new ArrayList<>();
        String seg = null;
        for (String l :
                Files.readAllLines(Path.of(System.getenv("OLIVIADB_IMS_REF"), "oracle/ims/suites/ul1/LOAD.txt"))) {
            if (l.startsWith("S ")) {
                seg = l.substring(2).trim();
            } else if (l.startsWith("D ")) {
                out.add(new Object[] {seg, l.substring(2).getBytes(EBCDIC)});
            } else if (l.startsWith("H ")) {
                out.add(new Object[] {
                    seg, HexFormat.of().parseHex(l.substring(2).trim())
                });
            }
        }
        return out;
    }

    /** Segment data padded with blanks to the segment's length. */
    static byte[] seg(byte[] b, int len) {
        byte[] x = Arrays.copyOf(b, Math.max(len, b.length));
        Arrays.fill(x, b.length, x.length, (byte) 0x40);
        return x;
    }

    /** The script's customers, accounts and transactions as aggregates (field values decoded from the script's bytes). */
    static List<Cust> aggregates() throws IOException {
        List<Cust> cs = new ArrayList<>();
        List<Acct> accts = null;
        List<Txn> txns = null;
        for (Object[] r : loadScript()) {
            byte[] b = (byte[]) r[1];
            switch ((String) r[0]) {
                case "CUST" -> {
                    byte[] x = seg(b, 20);
                    accts = new ArrayList<>();
                    cs.add(new Cust(Codecs.decodeChar(x, 0, 6, EBCDIC), Codecs.decodeChar(x, 6, 14, EBCDIC), accts));
                }
                case "ACCT" -> {
                    byte[] x = seg(b, 16);
                    txns = new ArrayList<>();
                    accts.add(new Acct(Codecs.decodeChar(x, 0, 4, EBCDIC), Codecs.decodePacked(x, 4, 6, 2), txns));
                }
                case "TXN" -> {
                    byte[] x = seg(b, 12);
                    txns.add(new Txn(Codecs.decodeChar(x, 0, 8, EBCDIC), Codecs.decodeChar(x, 8, 4, EBCDIC)));
                }
                default -> {
                    // NOTE: not mapped.
                }
            }
        }
        return cs;
    }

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
    void loadThroughAggregatesIsTheReferenceBytes() throws IOException {
        List<Cust> load = aggregates();
        assertEquals(3, load.size());
        for (Cust c : load) {
            customers.insert(c);
        }

        List<String> mapped = List.of("CUST", "ACCT", "TXN");
        List<Object[]> want = new ArrayList<>();
        for (Object[] w : referenceRead()) {
            if (mapped.contains((String) w[0])) {
                want.add(w);
            }
        }
        assertEquals(10, want.size());
        List<Object[]> got = dli.execute("UL1PSBA", p -> {
            Pcb pcb = p.pcb(1);
            List<Object[]> out = new ArrayList<>();
            byte[] io = new byte[pcb.ioSize()];
            DliStatus st = pcb.call("GU", io, "CUST     ");
            while (st.ok() || "GA".equals(st.code()) || "GK".equals(st.code())) {
                int len = switch (pcb.segmentName()) {
                    case "CUST" -> 20;
                    case "ACCT" -> 16;
                    default -> 12;
                };
                out.add(new Object[] {pcb.segmentName(), Arrays.copyOf(io, len)});
                io = new byte[pcb.ioSize()];
                st = pcb.call("GN", io);
            }
            assertEquals("GB", st.code());
            return out;
        });
        assertEquals(want.size(), got.size());
        for (int i = 0; i < want.size(); i++) {
            assertEquals(want.get(i)[0], got.get(i)[0], "segment " + (i + 1));
            byte[] g = (byte[]) got.get(i)[1];
            assertArrayEquals(
                    Arrays.copyOf((byte[]) want.get(i)[1], g.length), g, "segment " + (i + 1) + " " + want.get(i)[0]);
        }

        // Read back lazily: the same aggregates, one call per segment and one per collection end.
        Calls calls = new Calls();
        sys.observe(calls);
        List<Cust> back = new ArrayList<>();
        int lists = 0;
        try (Stream<Cust> s = customers.streamAll()) {
            for (Cust c : (Iterable<Cust>) s::iterator) {
                List<Acct> as = new ArrayList<>();
                for (Acct a : c.accounts()) {
                    List<Txn> ts = new ArrayList<>();
                    for (Txn t : a.transactions()) {
                        ts.add(t);
                    }
                    as.add(new Acct(a.number(), a.balance(), ts));
                    lists++;
                }
                lists++;
                back.add(new Cust(c.number(), c.name(), as));
            }
        }
        assertEquals(load, back);
        assertEquals(10 + lists + 1, calls.count(), calls.list().toString());
    }
}
