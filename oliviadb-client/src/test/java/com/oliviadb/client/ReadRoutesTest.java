// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * OliviaDB/oliviadb#969: a read sent as {@code POST} whose answer is lost wrote nothing, so it is
 * sent again like a {@code GET}. Which {@code POST} routes read is checked against the API
 * description of the server under test, so a new route has to be named as a read or a write.
 */
class ReadRoutesTest {
    /** The {@code POST} routes of the API description that change something. */
    static final List<String> WRITES = List.of(
            "/v1/admin/aggregates/erase",
            "/v1/admin/aggregates:erase",
            "/v1/admin/bulk/load",
            "/v1/admin/confirmations/{nonce}",
            "/v1/admin/memory/aliases",
            "/v1/admin/memory/aliases/remove",
            "/v1/admin/memory/index/purge",
            "/v1/admin/reorg",
            "/v1/admin/subjects/erase",
            "/v1/admin/subjects:erase",
            "/v1/aggregates/{path}",
            "/v1/memory/attributes",
            "/v1/memory/consolidate",
            "/v1/memory/episodes/retract",
            "/v1/memory/facts",
            "/v1/memory/facts/retract",
            "/v1/memory/feedback",
            "/v1/memory/remember",
            "/v1/proposals",
            "/v1/proposals/{id}/approve",
            "/v1/proposals/{id}/reject",
            "/v1/proposals/{id}/withdraw",
            "/v1/state/append",
            "/v1/state/delete",
            "/v1/state/put",
            "/v1/state/update",
            "/v1/swarm/claim",
            "/v1/swarm/heartbeat",
            "/v1/swarm/release",
            "/v1/txn",
            "/v1/watches");

    static final List<String> READS = List.of(
            "/v1/admin/subjects/export",
            "/v1/aggregates:batch-get",
            "/v1/aggregates:batchGet",
            "/v1/data/recall",
            "/v1/memory/episodes/list",
            "/v1/memory/expand",
            "/v1/memory/export",
            "/v1/memory/facts/list",
            "/v1/memory/query",
            "/v1/memory/read",
            "/v1/memory/recall",
            "/v1/memory/search",
            "/v1/search/Customer",
            "/v1/state/get",
            "/v1/state/get_many",
            "/v1/state/list",
            "/v1/state/namespaces",
            "/v1/state/search",
            "/v1/vector-search/doc_vec");

    /** A route template with its {@code {name}} segments filled in. */
    private static String concrete(String template) {
        return template.replaceAll("\\{\\w+}", "x");
    }

    /** {@code remember} is a write that is safe to send again only under a {@code step_id}. */
    private static boolean retrySafe(String template) {
        return OliviaDbClient.retrySafe("POST", concrete(template), Map.of());
    }

    @Test
    void everyReadIsSentAgainAndNoWriteIs() {
        for (String p : READS) {
            assertTrue(retrySafe(p), p);
            assertTrue(retrySafe(p + "?x=1"), p);
        }
        for (String p : WRITES) {
            assertFalse(retrySafe(p), p);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void everyPostRouteOfTheServerIsAReadOrAWrite() {
        try (OliviaDbClient c = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build()) {
            JsonNode paths = c.request("GET", "/v1/openapi.json", null).get("paths");
            paths.fieldNames().forEachRemaining(template -> {
                if (paths.get(template).has("post")) {
                    assertNotEquals(
                            retrySafe(template),
                            WRITES.contains(template),
                            template + ": a read in retrySafe or a write here, never both");
                }
            });
        }
    }
}
