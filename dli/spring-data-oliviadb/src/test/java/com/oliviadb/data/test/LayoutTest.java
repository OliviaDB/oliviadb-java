// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.layout.SegmentLayout;
import com.oliviadb.data.mapping.OliviaDbMappingContext;
import com.oliviadb.data.test.BankApp.Account;
import com.oliviadb.data.test.BankApp.Customer;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.FieldType;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.Segment;
import com.oliviadb.dli.mapping.When;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * The layout a Java segment type defines, in the form of spec/schema.md 4.1: its canonical
 * JSON and content hash, which depend on the fields' places, lengths, encodings and variants
 * and not on Java names.
 */
class LayoutTest {
    final OliviaDbMappingContext ctx = new OliviaDbMappingContext();

    SegmentLayout layout(Class<?> t) {
        return ctx.getRequiredPersistentEntity(t).layout(Runtime.EBCDIC);
    }

    @Segment(name = "ACCT", database = "BANKDB", length = 16)
    record SameFieldsOtherNames(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String id,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 2)
            BigDecimal amount) {}

    @Segment(name = "ACCT", database = "BANKDB", length = 16)
    record OtherScale(
            @Key @Field(name = "ANO", offset = 0, length = 4)
            String id,

            @Field(name = "BAL", offset = 4, length = 6, type = FieldType.PACKED, scale = 3)
            BigDecimal amount) {}

    /** A REDEFINES: a person's birth date or a company's register number at the same place. */
    @Segment(name = "PARTY", database = "PDB", length = 20)
    record Party(
            @Key @Field(name = "PNO", offset = 0, length = 4)
            String number,

            @Field(name = "KIND", offset = 4, length = 1) String kind,

            @When(field = "KIND", values = "P")
            @Field(name = "BIRTH", offset = 5, length = 8, type = FieldType.ZONED, signed = false)
            Long birth,

            @When(
                    field = "KIND",
                    values = {"C", "G"})
            @Field(name = "REGNO", offset = 5, length = 10)
            String regNo) {}

    @Test
    void canonicalForm() throws Exception {
        ctx.getRequiredPersistentEntity(Customer.class);
        SegmentLayout c = layout(Customer.class);
        assertEquals(
                "{\"fields\":["
                        + "{\"encoding\":\"char(37)\",\"length\":6,\"name\":\"CNO\",\"number\":1,\"offset\":0},"
                        + "{\"encoding\":\"char(37)\",\"length\":12,\"name\":\"NAME\",\"number\":2,\"offset\":6},"
                        + "{\"encoding\":\"char(37)\",\"length\":12,\"name\":\"CITY\",\"number\":3,\"offset\":18}],"
                        + "\"ims\":{\"dbd\":\"BANKDB\"},\"length\":30,\"node_type\":\"CUST\",\"variants\":[]}",
                c.canonicalJson());
        String sha = HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(c.canonicalJson().getBytes(StandardCharsets.UTF_8)));
        assertEquals(sha, c.contentHash());
        assertEquals("sha256:" + sha, c.id());
        assertTrue(
                c.registrationJson()
                        .contains(",\"source\":{\"kind\":\"java\",\"name\":\"com.oliviadb.data.test.BankApp$Customer\","
                                + "\"text\":\"@Segment(name = \\\"CUST\\\""),
                c.registrationJson());
        // A dependent takes its root's database.
        assertEquals(
                "{\"fields\":["
                        + "{\"encoding\":\"char(37)\",\"length\":4,\"name\":\"ANO\",\"number\":1,\"offset\":0},"
                        + "{\"encoding\":\"packed\",\"length\":6,\"name\":\"BAL\",\"number\":2,\"offset\":4,\"scale\":2,\"signed\":true}],"
                        + "\"ims\":{\"dbd\":\"BANKDB\"},\"length\":16,\"node_type\":\"ACCT\",\"variants\":[]}",
                layout(Account.class).canonicalJson());
    }

    @Test
    void variants() {
        SegmentLayout p = layout(Party.class);
        assertEquals(
                "{\"fields\":["
                        + "{\"encoding\":\"char(37)\",\"length\":4,\"name\":\"PNO\",\"number\":1,\"offset\":0},"
                        + "{\"encoding\":\"char(37)\",\"length\":1,\"name\":\"KIND\",\"number\":2,\"offset\":4}],"
                        + "\"ims\":{\"dbd\":\"PDB\"},\"length\":20,\"node_type\":\"PARTY\",\"variants\":["
                        + "{\"discriminator\":2,\"fields\":[{\"encoding\":\"char(37)\",\"length\":10,\"name\":\"REGNO\",\"number\":4,\"offset\":5}],\"values\":[\"C\",\"G\"]},"
                        + "{\"discriminator\":2,\"fields\":[{\"encoding\":\"zoned\",\"length\":8,\"name\":\"BIRTH\",\"number\":3,\"offset\":5,\"scale\":0,\"signed\":false}],\"values\":[\"P\"]}]}",
                p.canonicalJson());
        Charset e = Charset.forName("IBM037");
        // Variants in order of discriminator, then values.
        assertEquals(2, p.variantOf("P001P19900101      ".getBytes(e)));
        assertEquals(1, p.variantOf("P002GREG12345      ".getBytes(e)));
        assertEquals(0, p.variantOf("P003X              ".getBytes(e)));
    }

    @Test
    void hashFollowsTheLayoutNotTheJavaNames() {
        ctx.getRequiredPersistentEntity(Customer.class);
        assertEquals(
                layout(Account.class).contentHash(),
                layout(SameFieldsOtherNames.class).contentHash());
        assertNotEquals(
                layout(Account.class).contentHash(), layout(OtherScale.class).contentHash());
        // Another runtime is another layout (character set, byte order).
        assertNotEquals(
                layout(Account.class).contentHash(),
                ctx.getRequiredPersistentEntity(Account.class)
                        .layout(Runtime.ASCII_LE)
                        .contentHash());
    }
}
