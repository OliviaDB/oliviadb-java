// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import org.junit.jupiter.api.Test;

/**
 * The typed exceptions and the problem members. The documents are those of core
 * docs/network-api.md, "Problem documents" (members index, existing, grant, limit, field, target;
 * version on outcome-unknown).
 */
class ProblemTest {
    static JsonNode json(String s) {
        try {
            return OliviaDbClient.JSON.readTree(s);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void statusPicksTheSubtype() {
        assertInstanceOf(OliviaDbException.NotFoundException.class, OliviaDbException.of(404, json("{}")));
        assertInstanceOf(OliviaDbException.ConflictException.class, OliviaDbException.of(409, json("{}")));
        assertInstanceOf(OliviaDbException.PreconditionFailedException.class, OliviaDbException.of(412, json("{}")));
        assertInstanceOf(OliviaDbException.ForbiddenException.class, OliviaDbException.of(403, json("{}")));
        assertInstanceOf(OliviaDbException.InvalidRequestException.class, OliviaDbException.of(422, json("{}")));
        assertInstanceOf(OliviaDbException.InvalidRequestException.class, OliviaDbException.of(400, json("{}")));
        assertInstanceOf(OliviaDbException.UnavailableException.class, OliviaDbException.of(503, json("{}")));
        assertEquals(
                OliviaDbException.class, OliviaDbException.of(429, json("{}")).getClass());
    }

    @Test
    void outcomeUnknownCarriesTheVersion() {
        OliviaDbException e = OliviaDbException.of(
                504, json("{\"type\":\"outcome-unknown\",\"detail\":\"committed on this node\",\"version\":42}"));
        OliviaDbException.OutcomeUnknownException o =
                assertInstanceOf(OliviaDbException.OutcomeUnknownException.class, e);
        assertEquals(42, o.version().getAsLong());
        assertTrue(OliviaDbException.of(504, json("{\"type\":\"outcome-unknown\"}"))
                .getClass()
                .equals(OliviaDbException.OutcomeUnknownException.class));
    }

    @Test
    void conflictNamesTheIndexAndTheExistingNode() {
        OliviaDbException e = OliviaDbException.of(
                409, json("{\"type\":\"conflict\",\"index\":\"entry_by_ref\",\"existing\":\"Account/A-1/Entry/5\"}"));
        assertEquals("entry_by_ref", e.index().orElseThrow());
        assertEquals("Account/A-1/Entry/5", e.existing().orElseThrow());
        assertTrue(e.grant().isEmpty());
        assertTrue(e.limit().isEmpty());
    }

    @Test
    void aRefusalSaysWhichOperationItCameFromAndWhy() {
        // op_index and reason: spec native-protocol.md 4.11.
        OliviaDbException e =
                OliviaDbException.of(409, json("{\"type\":\"conflict\",\"op_index\":2,\"reason\":\"unique-index\"}"));
        assertEquals(2, e.opIndex().getAsInt());
        assertEquals("unique-index", e.reason().orElseThrow());
        OliviaDbException bad = OliviaDbException.of(409, json("{\"type\":\"conflict\",\"op_index\":-1,\"reason\":7}"));
        assertTrue(bad.opIndex().isEmpty());
        assertTrue(bad.reason().isEmpty());
    }

    @Test
    void forbiddenNamesTheGrantAndItsLimit() {
        OliviaDbException e = OliviaDbException.of(403, json("{\"grant\":\"range Account/{n}/Entry\",\"limit\":100}"));
        assertEquals("range Account/{n}/Entry", e.grant().orElseThrow());
        assertEquals(100, e.limit().getAsLong());
    }

    @Test
    void forbiddenNamesTheScopeAndTheRecordsACrossingTransactionWrote() {
        OliviaDbException e = OliviaDbException.of(
                403, json("{\"scope\":\"aggregate\",\"records\":[\"Account/A-1\",\"Account/A-2\"]}"));
        assertInstanceOf(OliviaDbException.ForbiddenException.class, e);
        assertEquals("aggregate", e.scope().orElseThrow());
        assertEquals(java.util.List.of("Account/A-1", "Account/A-2"), e.records());
        OliviaDbException big =
                OliviaDbException.of(413, json("{\"scope\":\"cross\",\"grant\":\"txn scope cross\",\"limit\":10}"));
        assertEquals("cross", big.scope().orElseThrow());
        assertEquals(10, big.limit().getAsLong());
        assertTrue(big.records().isEmpty());
        OliviaDbException plain = OliviaDbException.of(403, json("{}"));
        assertTrue(plain.scope().isEmpty());
        assertTrue(plain.records().isEmpty());
    }

    @Test
    void invalidReferenceNamesTheFieldAndTheTarget() {
        OliviaDbException e = OliviaDbException.of(422, json("{\"field\":\"customer\",\"target\":\"Customer/NOPE\"}"));
        assertEquals("customer", e.field().orElseThrow());
        assertEquals("Customer/NOPE", e.target().orElseThrow());
        assertTrue(e.index().isEmpty());
    }
}
