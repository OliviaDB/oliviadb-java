// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.dsl.Values;
import com.oliviadb.client.v2.Codecs;
import com.oliviadb.client.v2.Decimals;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What the parsers of dates, timestamps and decimals take and refuse (OliviaDB/oliviadb#341):
 * {@code conformance/value-parse.json} of the specification, kept as a copy in the test resources with its hash
 * pinned. The expected numbers were computed with Python's datetime and decimal.
 */
class ValueParseTest {
    static final String PINNED = "d3c909e50457a058f500776ce8fd69a3ec6a146e6788740dcd88679f499e9e12";
    static JsonNode doc;

    @BeforeAll
    static void load() throws Exception {
        byte[] raw;
        try (InputStream in = ValueParseTest.class.getResourceAsStream("/conformance/value-parse.json")) {
            assertNotNull(in, "conformance/value-parse.json is missing from the test resources");
            raw = in.readAllBytes();
        }
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
        assertEquals(PINNED, hash, "the copy differs from the specification's file: update both");
        doc = OliviaDbClient.JSON.readTree(raw);
        assertEquals(1, doc.get("version").asInt(), "a conformance version this client does not know");
    }

    private static JsonNode str(String s) {
        return JsonNodeFactory.instance.textNode(s);
    }

    @Test
    void datesParseAsTheTableSays() {
        for (JsonNode c : doc.get("date").get("accept")) {
            LocalDate want = LocalDate.ofEpochDay(c.get("days").asLong());
            JsonNode t = c.get("text");
            assertEquals(want, Values.DATE.apply(t), c.toString());
            assertEquals(want, Codecs.DATE.decode(t), c.toString());
        }
        for (JsonNode t : doc.get("date").get("refuse")) {
            assertNull(Values.DATE.apply(t), t.toString());
            assertThrows(RuntimeException.class, () -> Codecs.DATE.decode(t), t.toString());
        }
    }

    @Test
    void timestampsParseAsTheTableSays() {
        for (JsonNode c : doc.get("timestamp").get("accept")) {
            Instant want = Instant.EPOCH.plus(c.get("micros").asLong(), ChronoUnit.MICROS);
            assertEquals(want, Values.instant(c.get("text").asText()), c.toString());
            assertEquals(want, Codecs.TIMESTAMP.decode(c.get("text")), c.toString());
        }
        for (JsonNode t : doc.get("timestamp").get("refuse")) {
            assertNull(Values.instant(t.asText()), t.toString());
            assertThrows(RuntimeException.class, () -> Codecs.TIMESTAMP.decode(t), t.toString());
        }
    }

    @Test
    void decimalsParseAsTheTableSays() {
        for (JsonNode c : doc.get("decimal").get("accept")) {
            BigDecimal want = new BigDecimal(
                    new BigInteger(c.get("unscaled").asText()), c.get("scale").asInt());
            assertEquals(want, Values.DECIMAL.apply(c.get("text")), c.toString());
            assertEquals(want, Decimals.parse(c.get("text").asText()), c.toString());
        }
        for (JsonNode t : doc.get("decimal").get("refuse")) {
            assertNull(Values.DECIMAL.apply(str(t.asText())), t.toString());
            assertThrows(RuntimeException.class, () -> Decimals.parse(t.asText()), t.toString());
        }
    }
}
