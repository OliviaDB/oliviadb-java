// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#561, #321, #322: the members of a guarded write and the idempotency key, as spec
 * {@code native-protocol.md} 4.11 gives them ({@code where}/{@code after}: lists of {@code {name, cond}},
 * {@code if_version} as decimal text, {@code scope}, {@code returning}).
 */
class WriteGuardsTest {
    static final class Open extends Where {
        Open status(String s) {
            compare("status", Equality.EQ, s);
            return this;
        }
    }

    @Test
    void guardsGoIntoAnUpdateOperation() throws Exception {
        var o = new ObjectMapper().createObjectNode().put("op", "update");
        Guards.none()
                .where("open", new Open().status("open"))
                .after(new Open().status("open"))
                .ifVersion(9)
                .aggregate()
                .returning("balance")
                .into(o, true);
        assertEquals(
                new ObjectMapper()
                        .readTree(
                                "{\"op\":\"update\",\"where\":[{\"name\":\"open\",\"cond\":{\"status\":{\"eq\":\"open\"}}}],"
                                        + "\"if_version\":\"9\",\"scope\":\"aggregate\","
                                        + "\"after\":[{\"cond\":{\"status\":{\"eq\":\"open\"}}}],\"returning\":[\"balance\"]}"),
                o);
    }

    @Test
    void aDeleteTakesNoAfterOrReturning() {
        var o = new ObjectMapper().createObjectNode();
        assertThrows(
                IllegalStateException.class, () -> Guards.none().returning().into(o, false));
        assertThrows(
                IllegalStateException.class, () -> Guards.none().aggregate().into(o, true));
    }

    @Test
    void anInstantIsSentAsRfc3339() {
        var g = new Db.Get<Object>(null, null).asOf(java.time.Instant.parse("2026-12-18T12:00:00Z"));
        assertEquals("2026-12-18T12:00:00Z", g.params.get("as_of"));
    }

    @Test
    void theKeyIsPartOfTheTransactionBody() {
        var t = new Txn(null);
        t.idempotencyKey("post:r1");
        assertEquals("post:r1", Db.txnBodyOf(t).path("idempotency_key").textValue());
        assertThrows(IllegalArgumentException.class, () -> t.idempotencyKey(""));
    }
}
