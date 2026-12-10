// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Proposals through the native protocol client (core docs/proposals.md; tools/test-server.sh:
 * OLIVIADB_NATIVE_ADDR, OLIVIADB_PROPOSER_KEY, a key of the agent profile sdk-proposer, and
 * OLIVIADB_APPROVER_KEY, a key of the service profile sdk-approver, which approves its
 * proposals; schema tools/sdk.olv). Expected values follow from the profiles and the requests
 * made: a proposal changes nothing until approved, approval applies it, a record changed since
 * makes it stale (409), a rejection needs a reason.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_PROPOSER_KEY", matches = ".+")
@EnabledIfEnvironmentVariable(named = "OLIVIADB_APPROVER_KEY", matches = ".+")
@EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_ADDR", matches = ".+")
class ProposalsTest {
    static NativeClient connect(String key) {
        String[] a = System.getenv("OLIVIADB_NATIVE_ADDR").split(":");
        if ("1".equals(System.getenv("OLIVIADB_NATIVE_TLS"))) {
            NativeClient.TlsOptions tls =
                    new NativeClient.TlsOptions().caFile(java.nio.file.Path.of(System.getenv("OLIVIADB_CA_FILE")));
            return NativeClient.connectTls(a[0], Integer.parseInt(a[1]), tls, "token", key);
        }
        return NativeClient.connectTcp(a[0], Integer.parseInt(a[1]), "token", key);
    }

    static ArrayNode update(String shelf, String label) {
        ObjectNode op =
                OliviaDbClient.JSON.createObjectNode().put("op", "update").put("path", shelf);
        op.set("fields", OliviaDbClient.JSON.createObjectNode().put("label", label));
        return OliviaDbClient.JSON.createArrayNode().add(op);
    }

    static ObjectNode label(String l) {
        ObjectNode b = OliviaDbClient.JSON.createObjectNode();
        b.set("fields", OliviaDbClient.JSON.createObjectNode().put("label", l));
        return b;
    }

    static void status(int want, Runnable r) {
        OliviaDbException e = assertThrows(OliviaDbException.class, r::run);
        assertEquals(want, e.status());
    }

    @Test
    void submitInspectApproveRejectStaleWithdraw() {
        String shelf = "Shelf/pr" + ProcessHandle.current().pid();
        try (NativeClient agent = connect(System.getenv("OLIVIADB_PROPOSER_KEY"));
                NativeClient approver = connect(System.getenv("OLIVIADB_APPROVER_KEY"));
                NativeClient app = connect(System.getenv("OLIVIADB_API_KEY"))) {
            ObjectNode seed = label("old");
            ((ObjectNode) seed.get("fields")).put("count", 1);
            assertEquals(201, app.write("POST", shelf, seed).status);
            java.util.function.Supplier<String> now = () -> app.get(shelf, Map.of())
                    .toJson(false)
                    .get("fields")
                    .get("label")
                    .asText();
            JsonNode p = agent.proposalSubmit("relabel", update(shelf, "new"), null);
            String id = p.get("id").asText();
            assertEquals("pending", p.get("status").asText());
            assertEquals("sdk-proposer", p.get("author").asText());
            assertEquals("old", now.get());
            JsonNode g = approver.getProposal(id);
            JsonNode change = g.get("ops").get(0).get("changes").get("label");
            assertEquals("old", change.get("from").asText());
            assertEquals("new", change.get("to").asText());
            assertTrue(g.get("applies").get("ok").asBoolean());
            boolean listed = false;
            for (JsonNode x : approver.proposals(null, 1000, null).get("proposals")) {
                listed |= id.equals(x.get("id").asText());
            }
            assertTrue(listed);
            status(403, () -> agent.approveProposal(id, "")); // the proposer does not approve
            status(404, () -> app.getProposal(id)); // the application's profile does not see it
            assertEquals(
                    "approved", approver.approveProposal(id, "ok").get("status").asText());
            assertEquals("new", now.get());
            // A rejection says why.
            String q = agent.proposalSubmit("again", update(shelf, "rejected"), "1d")
                    .get("id")
                    .asText();
            status(422, () -> approver.rejectProposal(q, ""));
            assertEquals(
                    "rejected", approver.rejectProposal(q, "no").get("status").asText());
            assertEquals("new", now.get());
            // Stale: the record changed after the proposal read it.
            String s = agent.proposalSubmit("stale", update(shelf, "late"), null)
                    .get("id")
                    .asText();
            assertEquals(200, app.write("PATCH", shelf, label("meanwhile")).status);
            status(409, () -> approver.approveProposal(s, ""));
            assertEquals("meanwhile", now.get());
            assertEquals("stale", agent.getProposal(s).get("status").asText());
            String w = agent.proposalSubmit("oops", update(shelf, "x"), null)
                    .get("id")
                    .asText();
            assertEquals(
                    "withdrawn",
                    agent.withdrawProposal(w, "mistake").get("status").asText());
        }
    }
}
