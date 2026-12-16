// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#308: the CHANGE frame of an erased data subject has no node (spec
 * native-protocol.md 6.2: the erased flag, then the node's path, type and key after the parent). It
 * decodes as the HTTP stream's record with {@code "erased": true}; it used to fail with "a change without a node"
 * at the same frame at every resubscribe.
 */
class ErasedChangeTest {
    private static void lp(ByteArrayOutputStream b, String s) {
        byte[] x = s.getBytes(StandardCharsets.UTF_8);
        b.write(x.length); // every string here is shorter than 128 bytes: a one-byte varint
        b.writeBytes(x);
    }

    private static byte[] frame(int cflags, boolean identity) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(cflags);
        lp(b, "agg_77_0");
        b.writeBytes(new byte[] {0, 0, 0, 0, 0, 0, 0, 77});
        b.write(3);
        b.writeBytes(new byte[16]);
        lp(b, "");
        if (identity) {
            lp(b, "Person/P1");
            lp(b, "Person");
            lp(b, "{\"id\":\"P1\"}");
        }
        return b.toByteArray();
    }

    @Test
    void anErasedChangeDecodesWithItsIdentityAndNoSides() {
        ObjectNode j = new NativeClient.Change(frame(4, true), Map.of()).toJson();
        assertEquals("delete", j.get("op").asText());
        assertTrue(j.get("erased").asBoolean());
        assertEquals("Person/P1", j.get("path").asText());
        assertEquals("Person", j.get("type").asText());
        assertEquals("Person", j.get("collection").asText());
        assertEquals("P1", j.get("node_key").get("id").asText());
        assertEquals("agg_77_0", j.get("position").asText());
        assertFalse(j.has("before") || j.has("after"));
    }

    /**
     * The 0.5.2 server's erased CHANGE frame ends at the parent: no node, no identity. It decodes as an
     * erasure with an unknown identity (OliviaDB/oliviadb#308); the 0.5.4 decoder failed with "a frame shorter
     * than its fields" at it.
     */
    @Test
    void theOldErasedFrameThatEndsAtTheParentMeansErased() {
        for (int flags : new int[] {0, 4}) {
            ObjectNode j = new NativeClient.Change(frame(flags, false), Map.of()).toJson();
            assertEquals("delete", j.get("op").asText());
            assertTrue(j.get("erased").asBoolean());
            assertEquals("", j.get("path").asText());
            assertEquals("agg_77_0", j.get("position").asText());
            assertFalse(j.has("before") || j.has("after"));
        }
    }

    @Test
    void aTruncatedErasedFrameIsStillAnError() {
        byte[] full = frame(4, true);
        byte[] cut = java.util.Arrays.copyOf(full, full.length - 3);
        assertThrows(NativeClient.NativeProtocolException.class, () -> new NativeClient.Change(cut, Map.of()).toJson());
    }

    @Test
    void theTypedChangeCarriesErased() {
        com.fasterxml.jackson.databind.node.ObjectNode j = new NativeClient.Change(frame(4, false), Map.of()).toJson();
        var c = com.oliviadb.client.dsl.Change.<Object>of(j, Map.of());
        assertTrue(c.erased());
        assertEquals("delete", c.op());
        assertEquals(null, c.before());
        assertEquals(null, c.after());
    }
}
