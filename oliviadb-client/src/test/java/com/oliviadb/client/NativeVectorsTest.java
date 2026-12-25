// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The byte-level vectors of the native protocol (OliviaDB/oliviadb#437):
 * {@code conformance/native-frames.json}, kept as a copy in the test resources because CI has no
 * checkout of the specification. The bytes were written from the specification by an encoder of
 * its own ({@code conformance/native_frame_vectors.py} in oliviadb-spec). The copy's hash is
 * pinned: change the file and the hash together when the specification's file changes. The DL/I
 * frames are not read here: this client has no DL/I frames.
 */
class NativeVectorsTest {
    static final String PINNED = "b616bddf8dd83edb98dc04c323bfb6e9f2f798be87ead12cdad34ed2466d305c";
    static JsonNode doc;
    static final HexFormat HEX = HexFormat.of();

    @BeforeAll
    static void load() throws Exception {
        byte[] raw;
        try (InputStream in = NativeVectorsTest.class.getResourceAsStream("/conformance/native-frames.json")) {
            assertNotNull(in, "conformance/native-frames.json is missing from the test resources");
            raw = in.readAllBytes();
        }
        assertEquals(
                PINNED,
                HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(raw)),
                "the copy differs from the specification's file: update both");
        doc = OliviaDbClient.JSON.readTree(raw);
        assertEquals(1, doc.get("version").asInt(), "a conformance version this client does not know");
    }

    static JsonNode vec(String name) {
        for (String k : new String[] {"messages", "frames"}) {
            for (JsonNode m : doc.get(k)) {
                if (m.get("name").asText().equals(name)) {
                    return m;
                }
            }
        }
        throw new AssertionError("no vector " + name);
    }

    static byte[] body(String name) {
        return HEX.parseHex(vec(name).get("body").asText());
    }

    static Map<Long, NativeClient.Desc> descs() {
        Map.Entry<Long, NativeClient.Desc> d = NativeClient.describe(body("describe"));
        return new HashMap<>(Map.of(d.getKey(), d.getValue()));
    }

    static NativeClient.Rows rows(String name) {
        NativeClient.Rows r = new NativeClient.Rows();
        r.frames.add(body(name));
        r.frameDescs.add(descs());
        return r;
    }

    @Test
    void varintsAndFramesConform() {
        for (JsonNode c : doc.get("varints")) {
            long v = Long.parseUnsignedLong(c.get("value").asText());
            byte[] bytes = HEX.parseHex(c.get("hex").asText());
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            NativeClient.putVarint(o, v);
            assertArrayEquals(bytes, o.toByteArray(), c.toString());
            NativeClient.Rd r = new NativeClient.Rd(bytes);
            assertEquals(v, r.varint(), c.toString());
            assertTrue(r.done(), c.toString());
        }
        for (String k : new String[] {"frames", "messages"}) {
            for (JsonNode c : doc.get(k)) {
                if (c.get("flags").asInt() == 0) {
                    assertArrayEquals(
                            HEX.parseHex(c.get("bytes").asText()),
                            NativeClient.frame(
                                    c.get("op").asInt(),
                                    c.get("stream").asInt(),
                                    HEX.parseHex(c.get("body").asText())),
                            c.get("name").asText());
                }
            }
        }
    }

    @Test
    void descriptorsConform() {
        String layout = HEX.formatHex(java.util.stream.IntStream.range(0, 32)
                .collect(
                        ByteArrayOutputStream::new,
                        (o, i) -> o.write(i),
                        (a, b) -> a.write(b.toByteArray(), 0, b.size()))
                .toByteArray());
        for (String name : new String[] {"describe", "describe-with-presence"}) {
            Map.Entry<Long, NativeClient.Desc> e = NativeClient.describe(body(name));
            NativeClient.Desc d = e.getValue();
            assertEquals("describe".equals(name) ? 1L : 2L, e.getKey(), name);
            assertEquals("sha256:" + layout, d.layout, name);
            assertEquals("Account", d.typePath, name);
            assertEquals(1, d.key.size(), name);
            assertEquals("id", d.key.get(0).name, name);
            String[] want = {
                "1 name string(4) false 0 4 0 1",
                "2 ssn string(4) false 4 4 0 2",
                "3 balance decimal(18,2) false 8 10 2 1"
            };
            assertEquals(3, d.fields.size(), name);
            for (int i = 0; i < 3; i++) {
                NativeClient.Field f = d.fields.get(i);
                assertEquals(
                        want[i],
                        f.number + " " + f.name + " " + f.type.text + " " + f.tail + " " + f.offset + " " + f.length
                                + " " + f.scale + " " + f.shown,
                        name);
            }
        }
    }

    @Test
    void rowsConform() {
        NativeClient.Rows r = rows("rows-first");
        r.head(r.frames.get(0), true);
        assertEquals("", r.base);
        assertNull(r.version);
        List<NativeClient.Node> nodes = r.nodes();
        assertEquals(1, nodes.size());
        NativeClient.Node n = nodes.get(0);
        NativeClient.Desc d = n.desc;
        assertEquals(0, n.depth);
        assertEquals("Ann", n.str(d.field("name")));
        assertEquals(new BigDecimal("12345.67"), n.decimal(d.field("balance")));
        assertEquals(List.of("A1"), n.keyParts());

        r = rows("rows-last");
        r.head(r.frames.get(0), true);
        assertEquals(100L, r.version);
        assertEquals("A2", r.next);
        assertEquals(Map.of("Account/A1/Entry", "7"), r.cuts);
        n = r.nodes().get(0);
        assertEquals(List.of("Entry"), n.lists);
        assertEquals("***", n.json(n.desc.field("ssn")).asText());

        r = rows("rows-search");
        r.head(r.frames.get(0), true);
        assertEquals(42L, r.tokens);
        n = r.nodes().get(0);
        assertEquals("Account/A1", n.parent);
        assertEquals(1.5f, n.score);

        r = rows("rows-lookup");
        r.head(r.frames.get(0), true);
        assertEquals(55L, r.appliedThrough);
        assertEquals(Boolean.TRUE, r.caughtUp);
        List<NativeClient.Entry> es = r.entries();
        assertEquals(2, es.size());
        assertEquals("Account/A1/Entry/1", es.get(0).node.hit);
        assertNull(es.get(1).node);
        assertEquals("Account/A9", es.get(1).path);
        assertEquals("Account/A9/Entry/2", es.get(1).hitPath);
    }

    @Test
    void changesConform() {
        String key = "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf";
        List<JsonNode> got = new ArrayList<>();
        for (String name : new String[] {"change-insert", "change-replace", "change-erased"}) {
            got.add(new NativeClient.Change(body(name), descs()).toJson());
        }
        String[][] want = {{"p1", "insert"}, {"p2", "replace"}, {"p3", "delete"}};
        long[] versions = {7, 8, 9};
        for (int i = 0; i < 3; i++) {
            assertEquals(want[i][0], got.get(i).get("position").asText());
            assertEquals(want[i][1], got.get(i).get("op").asText());
            assertEquals(key, got.get(i).get("key").asText());
            assertEquals(versions[i], got.get(i).get("version").asLong());
        }
        assertFalse(got.get(0).has("before"));
        assertEquals("Ann", got.get(0).get("after").get("name").asText());
        assertEquals("Ann", got.get(1).get("before").get("name").asText());
        assertEquals("Ann", got.get(1).get("after").get("name").asText());
        JsonNode e = got.get(2);
        assertTrue(e.get("erased").asBoolean());
        assertEquals("Account/A1", e.get("path").asText());
        assertEquals("Account", e.get("type").asText());
        assertEquals("A1", e.get("node_key").get("id").asText());
    }
}
