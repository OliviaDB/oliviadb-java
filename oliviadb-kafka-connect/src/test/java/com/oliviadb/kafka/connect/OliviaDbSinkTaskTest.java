// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static com.oliviadb.kafka.connect.Fixtures.problem;
import static com.oliviadb.kafka.connect.Fixtures.props;
import static com.oliviadb.kafka.connect.Fixtures.rec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.connect.errors.ConnectException;
import org.apache.kafka.connect.errors.RetriableException;
import org.apache.kafka.connect.sink.SinkRecord;
import org.junit.jupiter.api.Test;

class OliviaDbSinkTaskTest {
    private static OliviaDbSinkTask task(Fixtures.Memory server, String... kv) {
        var t = new OliviaDbSinkTask();
        t.start(props(kv), server);
        return t;
    }

    private static List<SinkRecord> batch() {
        return List.of(
                rec("c", 0, "C1", Map.of("name", "Ada", "branch", "N")),
                rec("c", 1, "C2", Map.of("name", "Bo", "branch", "S")),
                rec("c", 2, "C1", Map.of("name", "Ada L", "branch", "N")),
                rec("c", 3, "C2", null),
                rec("c", 4, "C3", Map.of("name", "Cy", "branch", "N")));
    }

    @Test
    void recordsApplyInOrderAndTheLastWriteOfANodeWins() {
        var s = new Fixtures.Memory();
        task(s, "oliviadb.path", "Customer/{key}").put(batch());
        assertEquals(
                List.of(
                        "PUT /v1/aggregates/Customer/C1",
                        "PUT /v1/aggregates/Customer/C2",
                        "PUT /v1/aggregates/Customer/C1",
                        "DELETE /v1/aggregates/Customer/C2",
                        "PUT /v1/aggregates/Customer/C3"),
                s.calls);
        assertEquals(List.of("Customer/C1", "Customer/C3"), List.copyOf(s.nodes.keySet()));
        assertEquals(Map.of("name", "Ada L", "branch", "N"), s.nodes.get("Customer/C1"));
    }

    /** Connect delivers at least once: a batch again, in full or from an earlier offset, changes nothing. */
    @Test
    void aBatchDeliveredAgainLeavesTheSameNodes() {
        var s = new Fixtures.Memory();
        var t = task(s, "oliviadb.path", "Customer/{key}");
        t.put(batch());
        var once = new java.util.TreeMap<>(s.nodes);
        t.put(batch());
        assertEquals(once, s.nodes);
        t.put(batch().subList(2, 5)); // a redelivery from the middle of the batch
        assertEquals(once, s.nodes);
    }

    @Test
    void deletingANodeThatIsGoneIsNotAnError() {
        var s = new Fixtures.Memory();
        task(s, "oliviadb.path", "C/{key}").put(List.of(rec("t", 0, "gone", null)));
        assertEquals(List.of("DELETE /v1/aggregates/C/gone"), s.calls);
    }

    @Test
    void retryableErrorsAreRetriedThenSurfaceAsRetriable() {
        var s = new Fixtures.Memory();
        s.failures.add(problem(503, true, "unavailable"));
        s.failures.add(problem(429, false, "rate-limited"));
        task(s, "oliviadb.path", "C/{key}", "oliviadb.retry.backoff.ms", "1")
                .put(List.of(rec("t", 0, "k", Map.of("a", 1))));
        assertEquals(3, s.calls.size());
        assertEquals(Map.of("a", 1), s.nodes.get("C/k"));

        var s2 = new Fixtures.Memory();
        for (int i = 0; i < 3; i++) {
            s2.failures.add(problem(503, true, "unavailable"));
        }
        var t = task(s2, "oliviadb.path", "C/{key}", "oliviadb.retry.backoff.ms", "1", "oliviadb.max.retries", "2");
        assertThrows(RetriableException.class, () -> t.put(List.of(rec("t", 0, "k", Map.of("a", 1)))));
        assertEquals(3, s2.calls.size());
    }

    @Test
    void aRefusedRecordFailsTheTaskNamingTheRecordAndStopsTheBatch() {
        var s = new Fixtures.Memory();
        s.failures.add(problem(422, false, "invalid-field"));
        var t = task(s, "oliviadb.path", "C/{key}");
        var e = assertThrows(ConnectException.class, () -> t.put(batch()));
        assertTrue(e.getMessage().contains("c-0@0") && e.getMessage().contains("invalid-field"), e.getMessage());
        assertEquals(1, s.calls.size()); // nothing after the refused record was sent
        var e2 = assertThrows(ConnectException.class, () -> t.put(List.of(rec("c", 9, "k", "not a struct"))));
        assertTrue(e2.getMessage().contains("c-0@9"), e2.getMessage());
    }

    @Test
    void conflictsAreNotRetried() {
        var s = new Fixtures.Memory();
        s.failures.add(problem(409, false, "conflict"));
        var t = task(s, "oliviadb.path", "C/{key}");
        assertThrows(ConnectException.class, () -> t.put(List.of(rec("t", 0, "k", Map.of("a", 1)))));
        assertEquals(new ArrayList<>(List.of("PUT /v1/aggregates/C/k")), s.calls);
    }
}
