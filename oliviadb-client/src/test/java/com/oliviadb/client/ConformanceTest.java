// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The cross-language conformance cases of the specification (OliviaDB/oliviadb#150):
 * {@code conformance/value-text.json}, kept as a copy in the test resources because CI has no
 * checkout of the specification. The copy's hash is pinned: change the file and the hash
 * together when the specification's file changes. The expected texts were computed outside
 * OliviaDB (Python's decimal and datetime).
 */
class ConformanceTest {
    static final String PINNED = "a5f3a98c3e850844ebdcadcb2f57cc93e31169f68e330550d53745d89b77b8b8";
    static JsonNode doc;

    @BeforeAll
    static void load() throws Exception {
        byte[] raw;
        try (InputStream in = ConformanceTest.class.getResourceAsStream("/conformance/value-text.json")) {
            assertNotNull(in, "conformance/value-text.json is missing from the test resources");
            raw = in.readAllBytes();
        }
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
        assertEquals(PINNED, hash, "the copy differs from the specification's file: update both");
        doc = OliviaDbClient.JSON.readTree(raw);
        assertEquals(1, doc.get("version").asInt(), "a conformance version this client does not know");
    }

    @Test
    void decimalTextConforms() {
        for (JsonNode c : doc.get("decimal")) {
            assertEquals(
                    c.get("text").asText(),
                    NativeClient.decimalText(
                            new BigInteger(c.get("unscaled").asText()),
                            c.get("scale").asInt()),
                    c.toString());
        }
    }

    @Test
    void dateTextConforms() {
        for (JsonNode c : doc.get("date")) {
            assertEquals(
                    c.get("text").asText(), NativeClient.dateText(c.get("days").asLong()), c.toString());
        }
    }

    @Test
    void timestampTextConforms() {
        for (JsonNode c : doc.get("timestamp")) {
            assertEquals(
                    c.get("text").asText(),
                    NativeClient.timestampText(Long.parseLong(c.get("micros").asText())),
                    c.toString());
        }
    }
}
