// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A profile's settings are checked when the schema is written. */
class ProfileSettingsTest {
    @Test
    void statementsOfTheSchemaLanguageAreAccepted() {
        for (String setting : new String[] {
            "identity oidc client \"support-ui\"",
            "mode observe",
            "consistency follower max_lag 2s, as_of allowed",
            "txn scope cross max 100 records on (Item)",
            "purpose \"support // tickets\"",
            "idempotency keep 7d",
            "rows Item where id in (\"a\", \"b\")",
            "mask Item.id partial(4, fixed)",
            "pii masked on Item",
            "approve proposals of agent_a, agent_b",
            "quota 10 calls/min",
            "txn scope cross  // the default bound",
        }) {
            assertDoesNotThrow(() -> ProfileSettings.check("app", setting), setting);
        }
    }

    @Test
    void aSlipIsRefusedByTheProgramThatDeclaresIt() {
        String[][] slips = {
            {"txn scope cross max 100", "max N records"},
            {"txn scope cross max 1 records", "at least 2"},
            {"idempotency keep 1 day", "idempotency keep DURATION"},
            {"consistency eventual", "consistency strong|follower"},
            {"quota 10/min", "quota N calls"},
            {"isolation serializable", "a setting starts with"},
        };
        for (String[] slip : slips) {
            var refused = assertThrows(SchemaException.class, () -> ProfileSettings.check("app", slip[0]));
            assertTrue(refused.getMessage().contains(slip[1]), refused.getMessage());
            assertTrue(refused.getMessage().contains("profile app"), refused.getMessage());
        }
    }

    @Test
    void aGrantEndsWithAKeyOrATypeAsItsVerbSays() {
        for (String grant : new String[] {
            "get Item/{id}/**",
            "update Item/{id}/Part/*",
            "delete Item/{id}/Part/{no}",
            "list Item limit 100",
            "insert Item/{id}/Part",
            "propose update Item/{id}",
            "insert Item/**/Note",
        }) {
            assertDoesNotThrow(() -> ProfileSettings.check("app", grant), grant);
        }
        String one = "names one node: end the path with a key ({name} or *)";
        String many = "names a type of nodes: end the path with a type";
        String[][] refused = {
            {"update Item/{id}/Part", "update Item/{id}/Part: update " + one},
            {"get Item", "get Item: get " + one},
            {"delete Item  // all of them", "delete Item: delete " + one},
            {"propose update Item", "update Item: update " + one},
            {"list Item/{id}", "list Item/{id}: list " + many},
            {"insert Item/{id}/**", "insert Item/{id}/**: insert " + many},
        };
        for (String[] grant : refused) {
            var e = assertThrows(SchemaException.class, () -> ProfileSettings.checkGrant("app", grant[0]));
            assertEquals("profile app: " + grant[1], e.getMessage());
        }
    }
}
