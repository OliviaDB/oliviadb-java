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
        assertInstanceOf(OliviaDbException.RateLimitedException.class, OliviaDbException.of(429, json("{}")));
        assertInstanceOf(OliviaDbException.TooLargeException.class, OliviaDbException.of(413, json("{}")));
        assertInstanceOf(OliviaDbException.GoneException.class, OliviaDbException.of(410, json("{}")));
        assertEquals(
                OliviaDbException.class, OliviaDbException.of(500, json("{}")).getClass());
    }

    /** OliviaDB/oliviadb#326: a class per refusal, picked by the problem type and reason (spec native-protocol.md 4.11). */
    @Test
    void reasonAndTypePickTheRefusalClass() {
        var base = "{\"type\":\"https://olivia-db.com/problems/";
        assertInstanceOf(
                OliviaDbException.DuplicateKeyException.class,
                OliviaDbException.of(409, json(base + "conflict\",\"reason\":\"exists\"}")));
        var u = OliviaDbException.of(
                409,
                json(
                        base
                                + "conflict\",\"reason\":\"unique-index\",\"index\":\"ix\",\"path\":\"A/2\",\"existing\":\"A/1\"}"));
        assertInstanceOf(OliviaDbException.UniqueViolationException.class, u);
        assertEquals("A/2", u.path().orElseThrow());
        assertEquals("A/1", u.existing().orElseThrow());
        assertInstanceOf(
                OliviaDbException.ReferencedException.class,
                OliviaDbException.of(409, json(base + "conflict\",\"reason\":\"referenced\"}")));
        assertInstanceOf(
                OliviaDbException.IdempotencyConflictException.class,
                OliviaDbException.of(409, json(base + "idempotency-conflict\"}")));
        var c = OliviaDbException.of(
                412,
                json(base + "condition-failed\",\"condition_name\":\"open\",\"phase\":\"where\",\"path\":\"A/1\"}"));
        assertInstanceOf(OliviaDbException.ConditionFailedException.class, c);
        assertEquals("open", c.conditionName().orElseThrow());
        assertEquals("where", c.phase().orElseThrow());
        assertInstanceOf(
                OliviaDbException.StaleRecordException.class,
                OliviaDbException.of(412, json(base + "precondition-failed\",\"reason\":\"changed\"}")));
        assertInstanceOf(
                OliviaDbException.NotYetVisibleException.class,
                OliviaDbException.of(412, json(base + "not-yet-visible\"}")));
        assertEquals(
                OliviaDbException.PreconditionFailedException.class,
                OliviaDbException.of(412, json(base + "precondition-failed\"}")).getClass());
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

    /** Spec sdk-dsl.md 8: a 410 of a change stream that names {@code position-expired}. */
    @org.junit.jupiter.api.Test
    void aPositionThatExpiredNamesBothPositions() throws Exception {
        var e = OliviaDbException.of(
                410,
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree("{\"status\":410,\"reason\":\"position-expired\",\"position\":\"agg_1\","
                                + "\"oldest_position\":\"agg_9\"}"));
        var x = org.junit.jupiter.api.Assertions.assertInstanceOf(OliviaDbException.PositionExpiredException.class, e);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Optional.of("agg_1"), x.position());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Optional.of("agg_9"), x.oldestPosition());
    }
}
