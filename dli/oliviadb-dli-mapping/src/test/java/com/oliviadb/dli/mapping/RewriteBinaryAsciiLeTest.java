// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.OliviaDbSystem.SegmentRecord;
import com.oliviadb.dli.Runtime;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Binary numbers that releases up to 0.6.6 wrote big-endian in {@link Runtime#ASCII_LE}: the bytes
 * do not tell which order they are in, so the application says which records Java wrote (the
 * example of the upgrade notes).
 */
class RewriteBinaryAsciiLeTest {
    @Segment(name = "ITEM", database = "ITEMDB", length = 20)
    record Item(
            @Key @Field(name = "ITEMNO", offset = 0, length = 5)
            String itemNo,

            @Field(name = "QTY", offset = 5, length = 4, type = FieldType.BINARY)
            long qty) {}

    private static byte[] image(String key, int qty, boolean bigEndian) {
        byte[] b = new byte[20];
        java.util.Arrays.fill(b, (byte) ' ');
        System.arraycopy(key.getBytes(), 0, b, 0, 5);
        Codecs.encodeBinary(BigDecimal.valueOf(qty), b, 5, 4, 0, true, bigEndian ? Runtime.ASCII_BE : Runtime.ASCII_LE);
        return b;
    }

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
            try (DliProgram program = system.schedule("ITEMPSB", Runtime.ASCII_LE)) {
                // 00001 as 0.6.6 wrote it from Java, 00002 as a COBOL program wrote it.
                program.pcb(1).call("ISRT", image("00001", 120, true), "ITEM     ");
                program.pcb(1).call("ISRT", image("00002", 7, false), "ITEM     ");
            }

            // docs:begin
            Set<String> writtenByJava = Set.of("00001"); // from your own records: the bytes cannot tell
            List<SegmentRecord> records = new ArrayList<>();
            int changed = 0;
            for (SegmentRecord r : system.exportRecords("ITEMDB")) {
                byte[] image = r.image().clone();
                if (writtenByJava.contains(new String(image, 0, 5))) {
                    // QTY, S9(9) COMP at offset 5: read in the old order, written in the new one.
                    BigDecimal qty = Codecs.decodeBinary(image, 5, 4, 0, true);
                    Codecs.encodeBinary(qty, image, 5, 4, 0, true, Runtime.ASCII_LE);
                    changed++;
                }
                records.add(new SegmentRecord(r.segment(), image));
            }
            System.out.println(changed + " of " + records.size() + " segments rewritten");
            system.replaceRecords("ITEMDB", records, Runtime.ASCII_LE); // all or nothing; run it once
            // docs:end

            SegmentMapper<Item> item = SegmentMapper.of(Item.class, Runtime.ASCII_LE);
            List<Item> items = system.exportRecords("ITEMDB").stream()
                    .map(r -> item.read(r.image()))
                    .toList();
            assertEquals(List.of(new Item("00001", 120), new Item("00002", 7)), items);
        }
    }
}
