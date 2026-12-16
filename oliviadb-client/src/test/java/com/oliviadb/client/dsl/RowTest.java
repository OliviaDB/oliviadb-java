// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A decoder that reads through {@link Row} names the node and the field when a value is missing
 * or of another type (issue 29); the children of a model are never null, and a tree read tells a
 * cut listing from one that ended (issue 31; core docs/network-api.md, the node's {@code next}).
 */
class RowTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    record Entry(long seq, String memo) {}

    record Account(String number, long nextSeq, String note, Children<Entry> entries) {}

    static final ModelType<Entry> ENTRY = ModelType.<Entry>of("Account/Entry", "sha256:e")
            .key("seq", FieldType.INT64)
            .field(1, "memo", FieldType.string(20))
            .build(r -> new Entry(r.int64("seq"), r.str("memo")));

    static final ModelType<Account> ACCOUNT = ModelType.<Account>of("Account", "sha256:a")
            .key("number", FieldType.string(10))
            .field(1, "next_seq", FieldType.INT64)
            .optional(2, "note", FieldType.string(20))
            .child("entries", "Entry", () -> ENTRY)
            .build(r ->
                    new Account(r.str("number"), r.int64("nextSeq"), r.opt("note", String.class), r.list("entries")));

    static JsonNode json(String s) {
        try {
            return JSON.readTree(s);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final String ROOT =
            "\"type\":\"Account\",\"path\":\"Account/A-1\",\"layout\":\"sha256:a\",\"key\":{\"number\":\"A-1\"},\"version\":7";

    @Test
    void aMissingValueNamesTheNodeAndTheField() {
        // The runtime's own check misses nothing here: the decoder asks for a value the map lacks
        // (a generator/runtime mismatch), the case the issue reports.
        Row r = new Row(Map.of("number", "A-1"), "Account/A-1", Map.of("nextSeq", "next_seq"));
        DecodeException e = assertThrows(DecodeException.class, () -> r.int64("nextSeq"));
        assertTrue(e.getMessage().startsWith("Account/A-1.next_seq: "), e.getMessage());
        assertEquals("A-1", r.str("number"));
        assertNull(r.opt("note", String.class));
    }

    @Test
    void aValueOfAnotherTypeNamesTheNodeAndTheField() {
        Row r = new Row(Map.of("nextSeq", "7"), "Account/A-1", Map.of("nextSeq", "next_seq"));
        DecodeException e = assertThrows(DecodeException.class, () -> r.int64("nextSeq"));
        assertTrue(e.getMessage().contains("Account/A-1.next_seq"), e.getMessage());
        assertTrue(e.getMessage().contains("expected Long"), e.getMessage());
    }

    @Test
    void aFieldTheAnswerLacksIsADecodeExceptionWithTheNodePath() {
        JsonNode v = json("{" + ROOT + ",\"fields\":{}}");
        DecodeException e = assertThrows(DecodeException.class, () -> ACCOUNT.decode(v));
        assertTrue(e.getMessage().startsWith("Account/A-1.next_seq"), e.getMessage());
    }

    @Test
    void childrenAreNeverNullAndTheModelDoesNotCarryHowItWasRead() {
        JsonNode plain = json("{" + ROOT + ",\"fields\":{\"next_seq\":3}}");
        Account a = ACCOUNT.decode(plain);
        assertNotNull(a.entries());
        assertTrue(a.entries().isEmpty());
        assertFalse(Children.isRead(a.entries()));
        JsonNode tree = json("{" + ROOT + ",\"fields\":{\"next_seq\":3},\"children\":{\"Entry\":[]}}");
        Account t = ACCOUNT.decode(tree);
        assertTrue(Children.isRead(t.entries()));
        // an empty listing that was read equals the one that was not: no transport detail in equals
        assertEquals(a, t);
    }

    @Test
    void aListingEachCutIsAPageWithItsNext() {
        JsonNode tree = json(
                "{" + ROOT + ",\"fields\":{\"next_seq\":3},\"next\":{\"Account/A-1/Entry\":\"2\"},"
                        + "\"children\":{\"Entry\":["
                        + "{\"type\":\"Entry\",\"path\":\"Account/A-1/Entry/1\",\"layout\":\"sha256:e\",\"key\":{\"seq\":1},\"fields\":{\"memo\":\"a\"}},"
                        + "{\"type\":\"Entry\",\"path\":\"Account/A-1/Entry/2\",\"layout\":\"sha256:e\",\"key\":{\"seq\":2},\"fields\":{\"memo\":\"b\"}}]}}");
        Account a = ACCOUNT.decode(tree);
        Page<Entry> p = Children.page(a.entries());
        assertEquals(List.of(new Entry(1, "a"), new Entry(2, "b")), p.nodes());
        assertEquals("2", p.next());
        assertEquals(7, p.version());
        assertEquals("2", Children.next(a.entries()));
        // a listing that was not cut has no next
        JsonNode whole = json("{" + ROOT + ",\"fields\":{\"next_seq\":3},\"children\":{\"Entry\":[]}}");
        assertNull(Children.page(ACCOUNT.decode(whole).entries()).next());
    }

    @Test
    void aTreeTheServerCutIsNotRead() {
        // Issue 266: the 1000 nodes of a tree stopped it before its Entry listing; the answer names
        // that in `next` (an empty text), and the empty list must not read as "no entries".
        JsonNode cut = json("{" + ROOT + ",\"fields\":{\"next_seq\":3},\"next\":{\"Account/A-1/Entry\":\"\"},"
                + "\"children\":{\"Entry\":[]}}");
        Account a = ACCOUNT.decode(cut);
        assertTrue(a.entries().isEmpty());
        assertFalse(a.entries().isRead());
        assertFalse(Children.isRead(a.entries()));
        assertTrue(a.entries().isCut());
        assertEquals("", a.entries().next());
        // a cut elsewhere in the tree (another listing) also leaves the tree incomplete
        JsonNode elsewhere = json("{" + ROOT + ",\"fields\":{\"next_seq\":3},\"next\":{\"Account/A-1/Other\":\"\"},"
                + "\"children\":{\"Entry\":[]}}");
        assertFalse(ACCOUNT.decode(elsewhere).entries().isRead());
        assertNull(ACCOUNT.decode(elsewhere).entries().next());
        // without a cut the tree is complete, with an empty list that is data
        JsonNode whole = json("{" + ROOT + ",\"fields\":{\"next_seq\":3},\"children\":{\"Entry\":[]}}");
        assertTrue(ACCOUNT.decode(whole).entries().isRead());
        assertFalse(ACCOUNT.decode(whole).entries().isCut());
    }

    @Test
    void childrenAnswerForThemselvesWithoutStaticHelpers() {
        // OliviaDB/oliviadb#92 item 12: the component is a Children, whose methods are on it.
        Account a = ACCOUNT.decode(json("{" + ROOT + ",\"fields\":{\"next_seq\":3}}"));
        assertFalse(a.entries().isRead());
        Account t = ACCOUNT.decode(json("{" + ROOT
                + ",\"fields\":{\"next_seq\":3},\"next\":{\"Account/A-1/Entry\":\"2\"},\"children\":{\"Entry\":[]}}"));
        // the listing was cut: the tree was read, but not whole (issue 266)
        assertTrue(t.entries().isCut());
        assertFalse(t.entries().isRead());
        assertEquals("2", t.entries().next());
        assertEquals(7, t.entries().page().version());
        assertTrue(Children.of(List.of(new Entry(1, "a"))).isRead());
    }

    @Test
    void aPathClassRefusesAPathOfAnotherType() {
        // OliviaDB/oliviadb#92 item 11.
        Path node = Path.root("Customer").level("C1").child("Account").level("A1");
        node.requireType("Customer/Account", true);
        assertThrows(IllegalArgumentException.class, () -> node.requireType("Customer", true));
        assertThrows(IllegalArgumentException.class, () -> node.requireType("Customer/Account", false));
        Path.root("Customer").level("C1").child("Account").requireType("Customer/Account", false);
        Path.root("Customer").requireType("Customer", false);
    }

    @Test
    void aNodeKeepsItsPathAndSoDoesAChildReadInATree() {
        // Issue 32: the answer names every node's path ("Customer/C9/Note/~02" for a twin); a model
        // keeps it, so the child can be addressed without remembering its parent.
        ModelType<Path> child = ModelType.<Path>of("Account/Entry", "sha256:e")
                .key("seq", FieldType.INT64)
                .field(1, "memo", FieldType.string(20))
                .build(Row::path);
        ModelType<List<Path>> parent = ModelType.<List<Path>>of("Account", "sha256:a")
                .key("number", FieldType.string(10))
                .field(1, "next_seq", FieldType.INT64)
                .child("entries", "Entry", () -> child)
                .build(r -> r.list("entries"));
        JsonNode tree = json(
                "{" + ROOT + ",\"fields\":{\"next_seq\":3},\"children\":{\"Entry\":["
                        + "{\"type\":\"Entry\",\"path\":\"Account/A-1/Entry/~02\",\"layout\":\"sha256:e\",\"key\":{\"seq\":2},\"fields\":{\"memo\":\"b\"}}]}}");
        assertEquals(List.of(Path.of("Account/A-1/Entry/~02")), parent.decode(tree));
        assertEquals("Account/A-1/Entry/~02", parent.decode(tree).get(0).text());
        // An answer that names no path leaves it null: the model does not invent one.
        JsonNode bare =
                json("{\"type\":\"Entry\",\"layout\":\"sha256:e\",\"key\":{\"seq\":2},\"fields\":{\"memo\":\"b\"}}");
        assertNull(child.decode(bare));
    }
}
