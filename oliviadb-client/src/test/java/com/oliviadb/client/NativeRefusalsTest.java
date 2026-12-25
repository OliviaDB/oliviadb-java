// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * What the decoder reads and what it refuses of a descriptor and its rows (spec native-protocol.md
 * section 5, "What a client refuses"). The cases are a copy of the spec's
 * conformance/native-refusals.json, checked by its hash (OliviaDB/oliviadb#967).
 */
class NativeRefusalsTest {
    private static final String SPEC_SHA256 = "c6256394d389788090cf521a948e4f27a5799a09e1607bfaddec679e45be0451";

    private static byte[] raw() throws IOException {
        try (InputStream in = NativeRefusalsTest.class.getResourceAsStream("/conformance/native-refusals.json")) {
            return in.readAllBytes();
        }
    }

    /** Everything a caller can ask of an answer. */
    private static void read(String describe, String rows) {
        Map.Entry<Long, NativeClient.Desc> d =
                NativeClient.describe(HexFormat.of().parseHex(describe));
        NativeClient.Rows r = new NativeClient.Rows();
        r.frames.add(HexFormat.of().parseHex(rows));
        r.frameDescs.add(Map.of(d.getKey(), d.getValue()));
        for (NativeClient.Node node : r.nodes()) {
            node.keyParts();
            node.segment();
            for (var f : node.desc.fields) {
                node.str(f);
                node.integer(f);
                node.decimal(f);
                node.timestamp(f);
                node.date(f);
                node.json(f);
            }
        }
        r.toJson(false);
        r.toJson(true);
    }

    @Test
    void theCaseFileIsTheSpecs() throws IOException, NoSuchAlgorithmException {
        assertEquals(
                SPEC_SHA256,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw())));
    }

    @TestFactory
    Iterable<DynamicTest> eachCase() throws IOException {
        var tests = new java.util.ArrayList<DynamicTest>();
        for (JsonNode c : OliviaDbClient.JSON.readTree(raw()).path("cases")) {
            String name = c.path("name").asText();
            String outcome = c.path("outcome").asText();
            String describe = c.path("describe").asText();
            String rows = c.path("rows").asText();
            tests.add(DynamicTest.dynamicTest(outcome + ": " + name, () -> {
                if ("read".equals(outcome)) {
                    read(describe, rows);
                } else {
                    assertThrows(NativeClient.NativeProtocolException.class, () -> read(describe, rows));
                }
            }));
        }
        return tests;
    }
}
