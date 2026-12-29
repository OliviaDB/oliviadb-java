// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Against a real oliviadb-server named by OLIVIADB_SERVER_URL, OLIVIADB_API_KEY, OLIVIADB_ADMIN_KEY. */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbClientTest {
    static OliviaDbClient client(String key) {
        return OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(key)
                .build();
    }

    @Test
    void rememberRecallExpandPath() {
        OliviaDbClient oliviadb = client(System.getenv("OLIVIADB_API_KEY"));
        oliviadb.remember(
                "java", "Ann works at Acme.", "java-1", List.of("Ann"), List.of(new Fact("Ann", "employer", "Acme")));
        RecallResult r = oliviadb.recall("Where does Ann work?", 300);
        assertTrue(r.text().contains("Acme"), r.text());
        assertTrue(oliviadb.expand(r.pack(), r.items().get(0).ref()).has("text"));
        assertEquals(
                "Acme",
                oliviadb.path("ENTITY=Ann").path("facts").get(0).path("value").asText());
    }

    @Test
    void recallThreadOnlyKeepsOnlyTheEpisodesOfTheThread() {
        // docs/agent-memory.md (core), Recall: "thread_only" with a thread keeps only that thread's episodes;
        // without a thread the call is refused.
        OliviaDbClient oliviadb = client(System.getenv("OLIVIADB_API_KEY"));
        String who = "Zed" + Long.toString(System.nanoTime(), 36);
        String red = "t-red-" + who;
        String blue = "t-blue-" + who;
        oliviadb.remember(red, who + " ordered the crimson kettle.", "r-" + who, List.of(who), List.of());
        oliviadb.remember(blue, who + " ordered the azure kettle.", "b-" + who, List.of(who), List.of());
        String q = "Which kettle did " + who + " order?";
        RecallResult only = oliviadb.recall(q, 400, red, true);
        assertTrue(only.text().contains("crimson"), only.text());
        assertFalse(only.text().contains("azure"), only.text());
        assertThrows(IllegalArgumentException.class, () -> oliviadb.recall(q, 400, null, true));
        assertTrue(oliviadb.recall(q, 400, red, false).text().contains("crimson"));
    }

    @Test
    void bigTransactionTimes() {
        OliviaDbClient oliviadb = client(System.getenv("OLIVIADB_API_KEY"));
        JsonNode w = oliviadb.remember(
                "java",
                "Kai works at Initech.",
                "java-big",
                List.of("Kai"),
                List.of(new Fact("Kai", "employer", "Initech")));
        // Above 2^53 the server sends a decimal string; asLong() reads it exactly.
        assertTrue(w.path("wts").isTextual(), w.toString());
        long wts = w.path("wts").asLong();
        assertTrue(wts > (1L << 53) - 1);
        for (Object minTs : List.of(wts, w.path("wts").asText())) {
            assertTrue(oliviadb.recall(Map.of("query", "Where does Kai work?", "budget", 300, "min_ts", minTs))
                    .text()
                    .contains("Initech"));
        }
    }

    @Test
    void stateDeleteOfOneVisibility() {
        OliviaDbClient c = client(System.getenv("OLIVIADB_API_KEY"));
        List<String> ns = List.of("java-visibility", Long.toString(System.nanoTime()));
        for (String visibility : List.of("private", "tenant")) {
            c.statePut(
                    Map.of("namespace", ns, "key", "k", "value", Map.of("of", visibility), "visibility", visibility));
        }
        assertEquals(1, c.stateDelete(ns, "k", false, "tenant"));
        assertEquals("private", c.stateGet(ns, "k").path("value").path("of").asText());
    }

    @Test
    void stateUpdateCountsConcurrentIncrements() throws Exception {
        List<String> ns = List.of("java-tally", Long.toString(System.nanoTime()));
        List<Map<String, ?>> inc = List.of(Map.of("op", "inc", "path", "/n", "by", 1));
        Thread[] ts = new Thread[4];
        for (int i = 0; i < ts.length; i++) {
            ts[i] = new Thread(() -> {
                OliviaDbClient c = client(System.getenv("OLIVIADB_API_KEY"));
                for (int k = 0; k < 10; k++) {
                    c.stateUpdate(ns, "count", inc);
                }
            });
            ts[i].start();
        }
        for (Thread t : ts) {
            t.join();
        }
        JsonNode r = client(System.getenv("OLIVIADB_API_KEY"))
                .stateUpdate(ns, "count", List.of(Map.of("op", "inc", "path", "/n", "by", 0)));
        assertEquals(40, r.path("value").path("n").asInt(), r.toString());
    }

    @Test
    void operatorRoutesUseTheHttpRights() {
        String adminKey = System.getenv("OLIVIADB_ADMIN_KEY");
        String agentKey = System.getenv("OLIVIADB_API_KEY");
        OliviaDbClient admin = client(adminKey);
        assertTrue(admin.adminReport("stats").path("trees").isArray());
        assertEquals("clean", admin.adminReport("check").path("result").asText());
        assertTrue(admin.adminLayouts().path("layouts").isArray());
        assertThrows(IllegalArgumentException.class, () -> admin.adminReport("typo"));
        if (!agentKey.equals(adminKey)) {
            OliviaDbClient agent = client(agentKey);
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, () -> agent.adminReport("stats"))
                            .status());
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, agent::adminLayouts).status());
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, () -> agent.aggEraseSubject("Shelf", "S1"))
                            .status());
            assertEquals(
                    403,
                    assertThrows(OliviaDbException.class, agent::memoryIndexPurge)
                            .status());
        }
    }

    @Test
    void errorsAreProblems() {
        OliviaDbException e =
                assertThrows(OliviaDbException.class, () -> client("wrong").recall("x", 100));
        assertEquals(401, e.status());
        assertFalse(e.retryable());
        // A key without the admin scope is refused an admin route (when the server was
        // given a separate admin key, as both test servers of tools/test-server.sh are).
        if (!System.getenv("OLIVIADB_API_KEY").equals(System.getenv("OLIVIADB_ADMIN_KEY"))) {
            OliviaDbException f = assertThrows(
                    OliviaDbException.class,
                    () -> client(System.getenv("OLIVIADB_API_KEY")).exportSubject("Ann"));
            assertEquals(403, f.status());
        }
    }

    @Test
    void watchEvents() throws Exception {
        OliviaDbClient oliviadb = client(System.getenv("OLIVIADB_API_KEY"));
        String id = oliviadb.watchEntities(List.of("Yan"));
        CompletableFuture<WatchEvent> first = new CompletableFuture<>();
        Thread t = new Thread(() -> oliviadb.events(id, null, ev -> {
            first.complete(ev);
            return false;
        }));
        t.setDaemon(true);
        t.start();
        oliviadb.remember(
                "java", "Yan lives in Perm.", "java-w", List.of("Yan"), List.of(new Fact("Yan", "city", "Perm")));
        assertEquals("0", first.get(10, TimeUnit.SECONDS).id());
    }

    @Test
    void erasureNeedsConfirmation() {
        OliviaDbClient admin = client(System.getenv("OLIVIADB_ADMIN_KEY"));
        // The subject must be one the store holds: an unknown one is a 404 at this first step,
        // before another administrator is asked (core issue 161; spec/memory-index.md, Erasure).
        assertThrows(OliviaDbException.NotFoundException.class, () -> admin.eraseSubject("Nobody", null));
        client(System.getenv("OLIVIADB_API_KEY"))
                .remember("java", "Nobody was here.", "java-erase", List.of("Nobody"), List.of());
        JsonNode r = admin.eraseSubject("Nobody", null);
        assertFalse(r.path("input_required")
                .path("confirm")
                .path("params")
                .path("url")
                .asText()
                .isEmpty());
        OliviaDbException e = assertThrows(
                OliviaDbException.class,
                () -> admin.eraseSubject("Nobody", r.path("request_state").asText()));
        assertEquals(403, e.status());
    }

    @Test
    void statePagesFollowCursorsPastOnePage() {
        // 2,500 items and namespaces: more than a page (1000, spec server-limits.md 9).
        OliviaDbClient c = client(System.getenv("OLIVIADB_API_KEY"));
        String root = "java-pages-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        List<String> want = new java.util.ArrayList<>();
        for (int i = 0; i < 2500; i++) {
            String k = String.format("k%05d", i);
            c.statePut(Map.of(
                    "namespace", List.of(root, "items"), "key", k, "value", Map.of("kind", "x"), "index", false));
            c.statePut(Map.of("namespace", List.of(root, "ns", "n" + k), "key", "k", "value", 1, "index", false));
            want.add(k);
        }
        List<String> keys = new java.util.ArrayList<>();
        c.stateListAll(List.of(root, "items"), false)
                .forEach(i -> keys.add(i.path("key").asText()));
        assertEquals(want, keys);
        List<String> names = new java.util.ArrayList<>();
        c.stateNamespacesAll(List.of(root, "ns"), null)
                .forEach(n -> names.add(n.get(2).asText().substring(1)));
        assertEquals(want, names);
        List<String> hits = new java.util.ArrayList<>();
        c.stateSearchAll(Map.of("namespace_prefix", List.of(root, "items"), "filter", Map.of("kind", "x")))
                .forEach(h -> hits.add(h.path("key").asText()));
        assertEquals(want, hits.stream().sorted().toList());
        JsonNode p = c.stateListPage(List.of(root, "items"), null, 1000, false);
        assertEquals(1000, p.path("items").size());
        String next = p.path("next").asText();
        assertEquals(
                "k01000",
                c.stateListPage(List.of(root, "items"), next, 10, false)
                        .path("items")
                        .get(0)
                        .path("key")
                        .asText());
        OliviaDbException e = assertThrows(
                OliviaDbException.class, () -> c.stateSearch(Map.of("namespace_prefix", List.of(root), "after", next)));
        assertEquals(422, e.status());
        e = assertThrows(OliviaDbException.class, () -> c.stateNamespaces(List.of(root), null, 100000));
        assertEquals(422, e.status());
    }
}
