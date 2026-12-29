// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.Snapshot;
import com.oliviadb.client.v2.Bounds;
import com.oliviadb.client.v2.Cursor;
import com.oliviadb.client.v2.Listing;
import com.oliviadb.client.v2.NoCond;
import com.oliviadb.client.v2.Page;
import com.oliviadb.client.v2.WireException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#353 (spec {@code sdk-dsl.md} 3.2): the listings of the version 2 handle. The listing method has
 * the shape of what {@code oliviadb codegen --api 2 --lang java} writes.
 */
class V2ListingTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    record AccountKey(String number) {}

    private static Listing<String, AccountKey, NoCond> accounts(boolean stateAllowed, String customer) {
        return Listing.nodes(
                "Customer/" + customer + "/Account",
                n -> n.get("key").get("number").textValue(),
                k -> Bounds.key(JsonNodeFactory.instance.objectNode().put("number", k.number()), "number"),
                stateAllowed);
    }

    private static final class Pages implements JsonTransport {
        final List<JsonNode> answers = new ArrayList<>();
        final List<String> asked = new ArrayList<>();

        Pages page(String next, long version, String... numbers) {
            var v = JsonNodeFactory.instance.objectNode();
            var nodes = v.putArray("nodes");
            for (String n : numbers) {
                nodes.addObject().putObject("key").put("number", n);
            }
            v.put("next", next);
            v.put("version", version);
            answers.add(v);
            return this;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            asked.add(path);
            return answers.remove(0);
        }
    }

    @Test
    void thePagesAfterTheFirstAreReadAtItsVersion() {
        var t = new Pages().page("A1", 9, "A1").page(null, 9, "A2");
        var db = new V2Db(t);
        var listing = accounts(true, "C1")
                .from(new AccountKey("A0"))
                .to(new AccountKey("A,9"))
                .limit(1)
                .descending();
        Page<String> first = db.list(listing);
        assertEquals(List.of("A1"), first.items());
        assertTrue(first.hasMore() && first.oneState());
        Page<String> second = db.next(first).orElseThrow();
        assertFalse(second.hasMore());
        assertTrue(db.next(second).isEmpty());
        String base = "/v1/aggregates/Customer/C1/Account?from=A0&to=A%252C9";
        assertEquals(List.of(base + "&limit=1&order=desc", base + "&after=A1&limit=1&order=desc&as_of=9"), t.asked);
    }

    @Test
    void allReadsToTheEndOverEmptyPages() {
        var t = new Pages().page("A1", 9, "A1").page("A5", 9).page(null, 9, "A7");
        assertEquals(List.of("A1", "A7"), list(new V2Db(t).all(accounts(true, "C1"))));
    }

    private static List<String> list(Iterable<String> items) {
        var out = new ArrayList<String>();
        items.forEach(out::add);
        return out;
    }

    @Test
    void withoutAsOfThePageAndTheIterationSayThatTheStateChanged() {
        var t = new Pages().page("A1", 9, "A1").page(null, 11, "A2");
        var db = new V2Db(t);
        Page<String> first = db.list(accounts(false, "C1"));
        assertTrue(first.oneState());
        assertFalse(db.next(first).orElseThrow().oneState());
        assertEquals("/v1/aggregates/Customer/C1/Account?after=A1", t.asked.get(1));
        var walk = new V2Db(new Pages().page("A1", 9, "A1").page(null, 11, "A2")).all(accounts(false, "C1"));
        assertEquals(List.of("A1", "A2"), list(walk));
        assertFalse(walk.oneState());
    }

    @Test
    void aRequiredSnapshotPinsAndKeepsTheServersRefusal() {
        var t = new Pages().page("A1", 9, "A1").page(null, 9, "A2");
        list(new V2Db(t).all(accounts(false, "C1").snapshot(Snapshot.REQUIRED)));
        assertEquals("/v1/aggregates/Customer/C1/Account?after=A1&as_of=9", t.asked.get(1));
    }

    @Test
    void aCursorIsOfOneListingAndOrderAndCarriesTheState() {
        var t = new Pages().page("A1", 9, "A1").page(null, 9, "A2");
        var db = new V2Db(t);
        Cursor cursor = db.list(accounts(true, "C1")).cursor();
        for (var wrong : List.of(
                accounts(true, "C2").after(cursor),
                accounts(true, "C1").descending().after(cursor),
                accounts(true, "C1").after(new Cursor("zz")),
                accounts(true, "C1")
                        .after(new Cursor(
                                cursor.text().substring(0, cursor.text().length() - 1))),
                accounts(true, "C1").after(new Cursor(cursor.text() + "0")),
                accounts(true, "C1").after(new Cursor("")))) {
            assertThrows(WireException.class, () -> db.list(wrong));
        }
        assertEquals(1, t.asked.size());
        db.list(accounts(true, "C1").after(new Cursor(cursor.toString())));
        assertEquals("/v1/aggregates/Customer/C1/Account?after=A1&as_of=9", t.asked.get(1));
    }

    @Test
    void theTextOfACursor() {
        var t = new Pages().page("A1", 9, "A1");
        assertEquals(
                "ol1.WyI5IiwiQTEiXQ.829b4aa3bb3610d4",
                new V2Db(t).list(accounts(true, "C1")).cursor().text());
    }

    @Test
    void aCursorOf070GoesOn() {
        // What 0.7.0 gave out: the hex of ["listing","order","state","next"].
        String older = java.util.HexFormat.of()
                .formatHex("[\"Customer/C1/Account\",\"asc\",\"9\",\"A1\"]"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var t = new Pages().page(null, 9, "A2");
        new V2Db(t).list(accounts(true, "C1").after(new Cursor(older)));
        assertEquals("/v1/aggregates/Customer/C1/Account?after=A1&as_of=9", t.asked.get(0));
    }

    @Test
    void aBoundNamesTheLeadingPartsOfAKey() {
        var both = JsonNodeFactory.instance.objectNode().put("seq", 2).put("at", "a b");
        assertEquals("2,a%20b", Bounds.key(both, "seq", "at"));
        var later = JsonNodeFactory.instance.objectNode().put("at", "x");
        assertThrows(WireException.class, () -> Bounds.key(later, "seq", "at"));
    }
}
