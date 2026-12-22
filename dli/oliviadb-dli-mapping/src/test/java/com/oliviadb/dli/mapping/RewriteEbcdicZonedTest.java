// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.OliviaDbSystem.SegmentRecord;
import com.oliviadb.dli.Runtime;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Numbers that releases up to 0.6.5 wrote with EBCDIC zones in an ASCII runtime: they read, but a
 * key in that form is not found by its value until the database is rewritten (the example of the
 * server documentation's page on Java from DBD, PSB and copybooks).
 */
class RewriteEbcdicZonedTest {
    @Segment(name = "ITEM", database = "ITEMDB", length = 20)
    record Item(
            @Key @Field(name = "ITEMNO", offset = 0, length = 5, type = FieldType.ZONED, signed = false)
            long itemNo,

            @Field(name = "QTY", offset = 5, length = 5, type = FieldType.ZONED)
            long qty) {}

    @Test
    void rewritten(@TempDir Path dir) {
        try (OliviaDbSystem system = OliviaDbSystem.open(dir, false)) {
            system.define("""
                             DBD   NAME=ITEMDB,ACCESS=(HIDAM,VSAM)
                             DATASET DD1=ITEMDD
                             SEGM  NAME=ITEM,PARENT=0,BYTES=20
                             FIELD NAME=(ITEMNO,SEQ,U),START=1,BYTES=5,TYPE=C
                             DBDGEN
                             END
                    """);
            system.define("""
                             PCB   TYPE=DB,DBDNAME=ITEMDB,PROCOPT=A,KEYLEN=5
                             SENSEG NAME=ITEM,PARENT=0
                             PSBGEN LANG=COBOL,PSBNAME=ITEMPSB
                             END
                    """);
            String qualified = "ITEM    (ITEMNO  = 00042)";
            try (DliProgram program = system.schedule("ITEMPSB", Runtime.ASCII_BE)) {
                // Item 42, quantity -120, as 0.6.5 wrote it: F0F0F0F4F2 F0F0F1F2D0.
                byte[] old = HexFormat.of().parseHex("f0f0f0f4f2f0f0f1f2d0" + "20".repeat(10));
                program.pcb(1).call("ISRT", old, "ITEM     ");
                assertEquals(
                        "GE",
                        program.pcb(1).call("GU  ", new byte[20], qualified).code());
            }

            // docs:begin
            SegmentMapper<Item> item = SegmentMapper.of(Item.class, Runtime.ASCII_BE);
            List<SegmentRecord> records = new ArrayList<>();
            int changed = 0;
            for (SegmentRecord r : system.exportRecords("ITEMDB")) {
                byte[] image = item.write(item.read(r.image()), r.image()); // one mapper per segment type
                if (!Arrays.equals(image, r.image())) {
                    changed++;
                }
                records.add(new SegmentRecord(r.segment(), image));
            }
            System.out.println(changed + " of " + records.size() + " segments to rewrite");
            if (changed > 0) {
                system.replaceRecords("ITEMDB", records, Runtime.ASCII_BE); // all or nothing
            }
            // docs:end

            assertEquals(1, changed);
            try (DliProgram program = system.schedule("ITEMPSB", Runtime.ASCII_BE)) {
                byte[] io = new byte[20];
                assertTrue(program.pcb(1).call("GU  ", io, qualified).code().isBlank());
                assertEquals(new Item(42, -120), item.read(io));
                assertArrayEquals("000420012p".getBytes(), Arrays.copyOf(io, 10));
            }
        }
    }
}
