// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code toJson(false)} is for a node read; of a listing's answer it is the caller's mistake and
 * says so (OliviaDB/oliviadb#952). The answers are built from the "valid" case of
 * conformance/native-refusals.json: a head of 14 bytes (flags, version, base) and one node.
 */
class NativeListingJsonTest {
    /** The answer of the case's head and {@code count} copies of its node. */
    private static NativeClient.Rows answer(int count) throws IOException {
        try (InputStream in = NativeListingJsonTest.class.getResourceAsStream("/conformance/native-refusals.json")) {
            for (JsonNode c : OliviaDbClient.JSON.readTree(in.readAllBytes()).path("cases")) {
                if (!c.path("name").asText().equals("valid")) {
                    continue;
                }
                var d = NativeClient.describe(
                        HexFormat.of().parseHex(c.path("describe").asText()));
                String rows = c.path("rows").asText();
                NativeClient.Rows r = new NativeClient.Rows();
                r.frames.add(HexFormat.of()
                        .parseHex(rows.substring(0, 28) + rows.substring(28).repeat(count)));
                r.frameDescs.add(Map.of(d.getKey(), d.getValue()));
                return r;
            }
        }
        throw new AssertionError("no case \"valid\"");
    }

    @Test
    void aNodeReadGivesItsNode() throws IOException {
        assertEquals("Acct/A00001", answer(1).toJson(false).path("path").asText());
    }

    @Test
    void aListingIsNotANodeRead() throws IOException {
        for (int count : new int[] {0, 2}) {
            NativeClient.Rows r = answer(count);
            var e = assertThrows(IllegalStateException.class, () -> r.toJson(false));
            assertTrue(e.getMessage().contains("pass true to toJson"), e.getMessage());
            assertEquals(count, r.toJson(true).path("nodes").size());
        }
    }
}
