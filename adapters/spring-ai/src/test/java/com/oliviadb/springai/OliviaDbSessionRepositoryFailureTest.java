// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.oliviadb.client.OliviaDbException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;

/**
 * A failure in the middle of an append (OliviaDB/oliviadb#541), against a real oliviadb-server. The
 * failure is an event over the server's 1 MiB request limit (413), a refusal the server documents
 * (the body limit of the HTTP API), reached after the version was reserved.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbSessionRepositoryFailureTest {
    private static OliviaDbSessionRepository repo() {
        return new OliviaDbSessionRepository(
                OliviaDbSpringAiTest.oliviadb(),
                List.of("spring-ai-failure-test", UUID.randomUUID().toString()));
    }

    private static SessionEvent event(String sid, String id, int size) {
        return SessionEvent.builder()
                .id(id)
                .sessionId(sid)
                .type(EventType.MESSAGE)
                .message(new UserMessage("x".repeat(size)))
                .build();
    }

    private static List<String> ids(OliviaDbSessionRepository repo, String sid) {
        return repo.findEvents(sid, EventFilter.all()).stream()
                .map(SessionEvent::getId)
                .toList();
    }

    @Test
    void aBatchWhoseSecondEventFailsIsAllOrNothingAndCanBeRetried() {
        OliviaDbSessionRepository repo = repo();
        String sid = "s-" + UUID.randomUUID();
        repo.save(Session.builder().id(sid).build());
        SessionEvent ok = event(sid, "e1", 5);
        SessionEvent huge = event(sid, "e2", 1_100_000);
        assertThrows(OliviaDbException.class, () -> repo.appendEvents(sid, List.of(ok, huge), 0));
        assertEquals(0, repo.getEventVersion(sid));
        assertEquals(List.of(), ids(repo, sid));
        assertTrue(repo.appendEvents(sid, List.of(ok), 0));
        assertEquals(List.of("e1"), ids(repo, sid));
        assertEquals(1, repo.getEventVersion(sid));
    }

    @Test
    void aSingleEventThatFailsIsNotClaimedAndItsRetryFailsAgain() {
        OliviaDbSessionRepository repo = repo();
        String sid = "s-" + UUID.randomUUID();
        repo.save(Session.builder().id(sid).build());
        SessionEvent big = event(sid, "big", 1_100_000);
        assertThrows(OliviaDbException.class, () -> repo.appendEvent(big));
        assertThrows(OliviaDbException.class, () -> repo.appendEvent(big)); // not a silent success
        assertEquals(0, repo.getEventVersion(sid));
        assertEquals(List.of(), ids(repo, sid));
        repo.appendEvent(event(sid, "small", 5));
        assertEquals(List.of("small"), ids(repo, sid));
    }

    @Test
    void aClaimThatNamesNoStoredEventIsTakenOverByTheRetry() {
        List<String> root = List.of("spring-ai-failure-test", UUID.randomUUID().toString());
        OliviaDbSessionRepository repo = new OliviaDbSessionRepository(OliviaDbSpringAiTest.oliviadb(), root);
        String sid = "s-" + UUID.randomUUID();
        repo.save(Session.builder().id(sid).build());
        // What an append that ended after claiming its id (a crash, a rollback that could not run) leaves.
        OliviaDbSpringAiTest.oliviadb()
                .statePut(
                        List.of(root.get(0), root.get(1), "event-ids", OliviaDbSessionRepository.h(sid)),
                        OliviaDbSessionRepository.h("e1"),
                        java.util.Map.of("seq", -1),
                        null,
                        0L);
        repo.appendEvent(event(sid, "e1", 5));
        assertEquals(List.of("e1"), ids(repo, sid));
        repo.appendEvent(event(sid, "e1", 5)); // now it is stored: a replay is a no-op
        assertEquals(List.of("e1"), ids(repo, sid));
        assertEquals(1, repo.getEventVersion(sid));
    }
}
