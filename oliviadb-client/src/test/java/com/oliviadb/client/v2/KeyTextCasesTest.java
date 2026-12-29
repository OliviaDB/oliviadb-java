// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The text of a key: {@code conformance/key-text.json}, the specification's cases, which the server reads too. */
class KeyTextCasesTest {
    private static final String PINNED = "89c4bec1c28cec1bfb09cf58946ff389f19add63c4a930e5aeb44746f30639c7";

    @Test
    void theSharedCases() throws Exception {
        byte[] raw;
        try (var in = KeyTextCasesTest.class.getResourceAsStream("/conformance/key-text.json")) {
            raw = in.readAllBytes();
        }
        assertEquals(
                PINNED,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)));
        var json = new ObjectMapper();
        JsonNode cases = json.readTree(raw);
        assertEquals(1, cases.get("version").asInt());
        var levels = new TypeReference<List<List<String>>>() {};
        for (var c : cases.get("write")) {
            assertEquals(c.get("text").asText(), KeyText.encode(json.convertValue(c.get("levels"), levels)));
        }
        for (var list : List.of("write", "read")) {
            for (var c : cases.get(list)) {
                String text = c.get("text").asText();
                assertEquals(json.convertValue(c.get("levels"), levels), KeyText.parse(text), text);
            }
        }
        for (var bad : cases.get("refuse")) {
            assertThrows(WireException.class, () -> KeyText.parse(bad.asText()), bad.asText());
        }
    }
}
