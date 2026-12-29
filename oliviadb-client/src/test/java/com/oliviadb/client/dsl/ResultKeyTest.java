// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oliviadb.client.v2.KeyType;
import com.oliviadb.client.v2.NodeKey;
import com.oliviadb.client.v2.Txn;
import com.oliviadb.client.v2.Version;
import com.oliviadb.client.v2.Written;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A result and a change record give the node's typed key ({@code sdk-dsl.md} 3.10): no code parses a path. The
 * paths are in the request form of the network API, percent-encoded, a twin as {@code ~ordinal}.
 */
class ResultKeyTest {
    /** What the generator writes for a key, as far as reading one needs it. */
    record AccountKey(String no) implements NodeKey {
        static final KeyType<AccountKey> TYPE = new KeyType<>("Customer/Account", List.of("no"));

        static AccountKey fromWire(JsonNode key) {
            return new AccountKey(key.get("no").asText());
        }

        @Override
        public String tpath() {
            return TYPE.tpath();
        }

        @Override
        public com.fasterxml.jackson.databind.node.ObjectNode toWire() {
            return new ObjectMapper().createObjectNode().put("no", no);
        }
    }

    record NoteKey(String ordinal) implements NodeKey {
        static final KeyType<NoteKey> TYPE = new KeyType<>("Customer/Note", List.of());

        static NoteKey fromWire(JsonNode key) {
            return new NoteKey(key.get("~").asText());
        }

        @Override
        public String tpath() {
            return TYPE.tpath();
        }

        @Override
        public com.fasterxml.jackson.databind.node.ObjectNode toWire() {
            return new ObjectMapper().createObjectNode().put("~", ordinal);
        }
    }

    private static Change<Object> change(String path) {
        return new Change<>("k", "p", path, "Account", "replace", 7, null, null, false);
    }

    @Test
    void aResultAndAChangeRecordGiveTheTypedKey() throws Exception {
        var w = Written.fromWire(new ObjectMapper()
                .readTree(
                        "{\"version\":\"7\",\"results\":[{\"op\":\"insert\",\"path\":\"Customer/C%2F1/Account/A%2C1\"},"
                                + "{\"op\":\"insert\",\"path\":\"Customer/C1/Note/~80ff\"},{\"op\":\"unchanged\"}]}"));
        assertEquals(new AccountKey("A,1"), w.results().get(0).nodeKey(AccountKey.TYPE, AccountKey::fromWire));
        assertEquals(new NoteKey("80ff"), w.results().get(1).nodeKey(NoteKey.TYPE, NoteKey::fromWire));
        assertEquals(
                new AccountKey("A2"), change("Customer/C1/Account/A2").nodeKey(AccountKey.TYPE, AccountKey::fromWire));
        var other =
                assertThrows(RuntimeException.class, () -> w.results().get(0).nodeKey(NoteKey.TYPE, NoteKey::fromWire));
        assertTrue(other.getMessage().contains("Customer/Note"), other.getMessage());
        assertThrows(RuntimeException.class, () -> w.results().get(2).nodeKey(AccountKey.TYPE, AccountKey::fromWire));
        assertThrows(RuntimeException.class, () -> change("").nodeKey(AccountKey.TYPE, AccountKey::fromWire));
    }

    @Test
    void lastStepIsThePlaceOfTheStepJustMade() {
        var t = new Txn();
        assertThrows(IllegalStateException.class, t::lastStep);
        t.unchangedSince(Version.parse("7"), new AccountKey("A1"));
        assertEquals(0, t.lastStep());
    }
}
