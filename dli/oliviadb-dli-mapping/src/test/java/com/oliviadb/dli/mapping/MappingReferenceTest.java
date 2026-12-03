// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Pcb;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.SsaList;
import com.oliviadb.dli.mapping.Ul1Records.Acct;
import com.oliviadb.dli.mapping.Ul1Records.Cust;
import com.oliviadb.dli.mapping.Ul1Records.Txn;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Records written through the mapping must be the bytes the reference run stored, and
 * the reference run's bytes must read back as those records: the ul1 suite's database
 * (customers, accounts with a packed balance, transactions) loaded from Java records,
 * then read in hierarchic sequence and compared segment by segment with the hexadecimal
 * I/O areas the reference run's READ step printed ({@code OLIVIADB_IMS_REF}; skipped without).
 */
class MappingReferenceTest {
    static final String REF = System.getenv("OLIVIADB_IMS_REF");

    /** (segment, data bytes) of each GN in the reference READ step, in order. */
    static List<Object[]> referenceRead() throws IOException {
        String j = Files.readString(Path.of(REF, "oracle/golden/ims/ul1.json"));
        String read = j.substring(j.indexOf("\"READ\""));
        List<Object[]> out = new ArrayList<>();
        String seg = null;
        // The step's printed lines in order: a GN line names the segment, its "X" line
        // (the driver's hexadecimal dump of the I/O area) follows.
        Matcher m =
                Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(read.substring(read.indexOf("\"sysout\"") + 9));
        while (m.find()) {
            String l = m.group(1);
            // One pass over the database: up to GB.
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
    void recordsAreTheReferenceBytes() throws IOException {
        if (REF == null || REF.isEmpty() || !Files.exists(Path.of(REF, "oracle/golden/ims/ul1.json"))) {
            return;
        }
        Runtime rt = Runtime.EBCDIC;
        var cust = SegmentMapper.of(Cust.class, rt);
        var acct = SegmentMapper.of(Acct.class, rt);
        var txn = SegmentMapper.of(Txn.class, rt);
        HexFormat hex = HexFormat.of();
        // The suite's load, as records (values chosen to be the load script's data).
        List<Object> load = List.of(
                new Cust("C00001", "ALICE"),
                new Acct("A001", new BigDecimal("1250.00")),
                new Txn(20260101, "TXN1"),
                new Txn(20260102, "TXN2"),
                new Txn(20260102, "TXN3"),
                new Acct("A002", new BigDecimal("-5.00")),
                hex.parseHex("000ED5C1C6C9D9E2E340D5D6E3C5"),
                hex.parseHex("001CD5C2E2C5C3D6D5C46B40D3D6D5C7C5D940D5D6E3C540E3C5E7E3"),
                new Cust("C00002", "BOB"),
                new Acct("A003", new BigDecimal("0.00")),
                new Txn(20260105, "TXN4"),
                new Cust("C00003", "CAROL"),
                hex.parseHex("0004D5C3"));
        Path dir = Files.createTempDirectory("oliviadb-mapping-ul1");
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir, false)) {
            sys.loadLibrary(Path.of(REF, "oracle/ims/suites/ul1"));
            try (DliProgram p = sys.schedule("UL1PSBL", rt)) {
                Pcb pcb = p.pcb(1);
                for (Object o : load) {
                    if (o instanceof Cust c) {
                        cust.insert(pcb, c, null);
                    } else if (o instanceof Acct a) {
                        acct.insert(pcb, a, null);
                    } else if (o instanceof Txn t) {
                        txn.insert(pcb, t, null);
                    } else {
                        pcb.insert((byte[]) o, SsaList.of("NOTE"));
                    }
                }
            }
            List<Object[]> want = referenceRead();
            assertTrue(want.size() >= 10, "reference GN lines: " + want.size());
            List<Object> records =
                    load.stream().filter(o -> o instanceof Record).toList();
            int k = 0;
            int compared = 0;
            try (DliProgram p = sys.schedule("UL1PSBA", rt)) {
                Pcb pcb = p.pcb(1);
                for (Object[] w : want) {
                    byte[] io = new byte[pcb.ioSize()];
                    DliStatus st = pcb.call("GN", io);
                    assertTrue(st.ok() || "GA".equals(st.code()) || "GK".equals(st.code()), st.toString());
                    String seg = (String) w[0];
                    assertEquals(seg, pcb.segmentName());
                    byte[] ref = (byte[]) w[1];
                    SegmentMapper<? extends Record> m = switch (seg) {
                        case "CUST" -> cust;
                        case "ACCT" -> acct;
                        case "TXN" -> txn;
                        default -> null;
                    };
                    if (m == null) {
                        continue;
                    }
                    Record r = (Record) records.get(k++);
                    // Written by the mapping = stored by the reference run.
                    assertArrayEquals(
                            java.util.Arrays.copyOf(ref, m.length()),
                            java.util.Arrays.copyOf(io, m.length()),
                            seg + " " + r);
                    assertEquals(r, m.read(ref), seg);
                    compared++;
                }
            }
            assertEquals(records.size(), compared);
        }
    }
}
