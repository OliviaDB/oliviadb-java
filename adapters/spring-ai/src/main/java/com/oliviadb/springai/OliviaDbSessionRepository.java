// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.ai.session.support.SessionEventCodec.EncodedEvent;

/**
 * Spring AI 2.1 {@link SessionRepository} (the replacement of the deprecated {@code
 * ChatMemoryRepository}) on OliviaDB agent state.
 *
 * <p>Layout under the root namespace (default {@code spring-ai / sessions}); ids are keyed by
 * their SHA-256 so that any id (255 characters, {@code /}, {@code :}) is a valid key:
 *
 * <ul>
 *   <li>{@code [root, "session"] / h(id)}: {@code {id, createdAt, expiresAt, metadata, seq,
 *       eventVersion}}. Every change of a session goes through a compare-and-set on this document
 *       ({@code expected_version}), which is what makes {@code saveIfAbsent} and {@code
 *       appendEvents} atomic;
 *   <li>{@code [root, "events", h(id)] / seq}: one event per document, the key the 12-digit
 *       sequence number reserved on the session document, so a listing is the log in order;
 *   <li>{@code [root, "event-ids", h(id)] / h(eventId)}: the ids of the log, for the idempotent
 *       replay of {@code appendEvent};
 *   <li>{@code [root, "by-meta", name, h(value)] / h(id)}: the lookup of {@code findByMetadata},
 *       for every metadata entry whose value is a string, number or boolean. A hit is checked
 *       against the session before it is returned, so an entry left by a failed save is harmless.
 * </ul>
 *
 * <p>Event ids are unique per session here (a store keyed per session, which the contract allows).
 * The version is advanced when the sequence range is reserved, before the event documents are
 * written: a reader between the two sees the new version with the events still missing, as it
 * would see an append not yet made.
 */
public class OliviaDbSessionRepository implements SessionRepository {
    private static final int RETRIES = 50;

    private final OliviaDbClient db;
    private final List<String> root;
    private final SessionEventCodec codec = new SessionEventCodec();

    public OliviaDbSessionRepository(OliviaDbClient db) {
        this(db, List.of("spring-ai", "sessions"));
    }

    public OliviaDbSessionRepository(OliviaDbClient db, List<String> root) {
        this.db = db;
        this.root = List.copyOf(root);
    }

    // ---- keys ------------------------------------------------------------------------

    private static String h(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) {
                b.append(String.format("%02x", x));
            }
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> ns(String... more) {
        List<String> n = new ArrayList<>(root);
        n.addAll(List.of(more));
        return n;
    }

    private static String seqKey(long seq) {
        return String.format("%012d", seq);
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be null or empty");
        }
    }

    private static boolean isConflict(OliviaDbException e) {
        return e.status() == 409 || e.status() == 412;
    }

    // ---- sessions --------------------------------------------------------------------

    private Map<String, Object> doc(Session s, long seq, long version) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", s.id());
        v.put(
                "createdAt",
                s.createdAt() == null ? Instant.now().toString() : s.createdAt().toString());
        if (s.expiresAt() != null) {
            v.put("expiresAt", s.expiresAt().toString());
        }
        v.put("metadata", codec.toJson(s.metadata() == null ? Map.of() : s.metadata()));
        v.put("seq", seq);
        v.put("eventVersion", version);
        return v;
    }

    private Session toSession(JsonNode v) {
        Session.Builder b = Session.builder()
                .id(v.path("id").asText())
                .createdAt(Instant.parse(v.path("createdAt").asText()))
                .metadata(codec.fromJsonMap(v.path("metadata").asText("{}")));
        if (v.hasNonNull("expiresAt")) {
            b.expiresAt(Instant.parse(v.path("expiresAt").asText()));
        }
        return b.build();
    }

    private static Set<String> indexKeys(JsonNode metadata) {
        Set<String> out = new HashSet<>();
        metadata.fields().forEachRemaining(e -> {
            JsonNode x = e.getValue();
            if (x.isTextual() || x.isNumber() || x.isBoolean()) {
                out.add(e.getKey() + "\u0000" + x.asText());
            }
        });
        return out;
    }

    private void index(String id, Set<String> keys) {
        for (String k : keys) {
            int z = k.indexOf('\u0000');
            db.statePut(ns("by-meta", k.substring(0, z), h(k.substring(z + 1))), h(id), Map.of("id", id), null, null);
        }
    }

    private void unindex(String id, Set<String> keys) {
        for (String k : keys) {
            int z = k.indexOf('\u0000');
            db.stateDelete(ns("by-meta", k.substring(0, z), h(k.substring(z + 1))), h(id), false);
        }
    }

    private Set<String> indexKeysOf(JsonNode sessionDoc) {
        return indexKeys(parse(sessionDoc.path("metadata").asText("{}")));
    }

    private JsonNode parse(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Session save(Session session) {
        requireId(session.id());
        for (int i = 0; i < RETRIES; i++) {
            JsonNode cur = db.stateGet(ns("session"), h(session.id()));
            try {
                if (cur == null) {
                    db.statePut(ns("session"), h(session.id()), doc(session, 0, 0), null, 0L);
                    index(session.id(), indexKeys(parse(codec.toJson(session.metadata()))));
                    return findById(session.id());
                }
                JsonNode old = cur.path("value");
                Map<String, Object> v = new LinkedHashMap<>();
                Session keep = Session.builder()
                        .id(session.id())
                        .createdAt(Instant.parse(old.path("createdAt").asText()))
                        .expiresAt(session.expiresAt())
                        .metadata(session.metadata())
                        .build();
                v.putAll(doc(
                        keep, old.path("seq").asLong(), old.path("eventVersion").asLong()));
                db.statePut(
                        ns("session"),
                        h(session.id()),
                        v,
                        null,
                        cur.path("version").asLong());
                Set<String> before = indexKeysOf(old);
                Set<String> after = indexKeys(parse(codec.toJson(session.metadata())));
                Set<String> gone = new HashSet<>(before);
                gone.removeAll(after);
                unindex(session.id(), gone);
                index(session.id(), after);
                return keep;
            } catch (OliviaDbException e) {
                if (!isConflict(e)) {
                    throw e;
                }
            }
        }
        throw new IllegalStateException("session " + session.id() + " is changed faster than it can be saved");
    }

    @Override
    public boolean saveIfAbsent(Session session) {
        requireId(session.id());
        try {
            db.statePut(ns("session"), h(session.id()), doc(session, 0, 0), null, 0L);
        } catch (OliviaDbException e) {
            if (isConflict(e)) {
                return false;
            }
            throw e;
        }
        index(session.id(), indexKeys(parse(codec.toJson(session.metadata()))));
        return true;
    }

    @Override
    public Session findById(String sessionId) {
        requireId(sessionId);
        JsonNode d = db.stateGet(ns("session"), h(sessionId));
        return d == null ? null : toSession(d.path("value"));
    }

    @Override
    public List<Session> findByMetadata(String name, String value) {
        List<Session> out = new ArrayList<>();
        for (JsonNode e : db.stateListAll(ns("by-meta", name, h(value)), false)) {
            Session s = findById(e.path("value").path("id").asText());
            if (s != null
                    && s.metadata().containsKey(name)
                    && value.equals(String.valueOf(s.metadata().get(name)))) {
                out.add(s);
            }
        }
        out.sort(java.util.Comparator.comparing(Session::createdAt).thenComparing(Session::id));
        return out;
    }

    @Override
    public void delete(String sessionId) {
        requireId(sessionId);
        JsonNode d = db.stateGet(ns("session"), h(sessionId));
        if (d != null) {
            unindex(sessionId, indexKeysOf(d.path("value")));
            db.stateDelete(ns("session"), h(sessionId), false);
        }
        db.stateDelete(ns("events", h(sessionId)), null, true);
        db.stateDelete(ns("event-ids", h(sessionId)), null, true);
    }

    @Override
    public int deleteExpiredSessions(Instant before) {
        int n = 0;
        List<String> ids = new ArrayList<>();
        for (JsonNode e : db.stateListAll(ns("session"), false)) {
            JsonNode v = e.path("value");
            if (v.hasNonNull("expiresAt")
                    && Instant.parse(v.path("expiresAt").asText()).isBefore(before)) {
                ids.add(v.path("id").asText());
            }
        }
        for (String id : ids) {
            // Re-read: a session whose expiry was extended meanwhile is kept.
            JsonNode d = db.stateGet(ns("session"), h(id));
            if (d == null
                    || !d.path("value").hasNonNull("expiresAt")
                    || !Instant.parse(d.path("value").path("expiresAt").asText())
                            .isBefore(before)) {
                continue;
            }
            try {
                db.statePut(
                        ns("session"),
                        h(id),
                        d.path("value"),
                        null,
                        d.path("version").asLong());
            } catch (OliviaDbException e) {
                if (isConflict(e)) {
                    continue; // changed concurrently (saved, appended to): kept
                }
                throw e;
            }
            delete(id);
            n++;
        }
        return n;
    }

    // ---- events ----------------------------------------------------------------------

    private Map<String, Object> eventDoc(SessionEvent e) {
        EncodedEvent enc = codec.encode(e);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", e.getId());
        v.put("timestamp", e.getTimestamp().toString());
        v.put("type", enc.type().name());
        if (enc.messageType() != null) {
            v.put("messageType", enc.messageType().name());
        }
        if (enc.text() != null) {
            v.put("text", enc.text());
        }
        v.put("payload", enc.payload());
        v.put("metadata", codec.toJson(e.getMetadata()));
        return v;
    }

    private SessionEvent toEvent(String sessionId, JsonNode v) {
        EncodedEvent enc = new EncodedEvent(
                EventType.of(v.path("type").asText()),
                v.hasNonNull("messageType")
                        ? MessageType.valueOf(v.path("messageType").asText())
                        : null,
                v.hasNonNull("text") ? v.path("text").asText() : null,
                v.path("payload").asText("{}"));
        return codec.decode(enc)
                .id(v.path("id").asText())
                .sessionId(sessionId)
                .timestamp(Instant.parse(v.path("timestamp").asText()))
                .metadata(codec.fromJsonMap(v.path("metadata").asText("{}")))
                .build();
    }

    private void writeEvents(String sessionId, long firstSeq, List<SessionEvent> events) {
        long seq = firstSeq;
        for (SessionEvent e : events) {
            db.statePut(ns("events", h(sessionId)), seqKey(seq++), eventDoc(e), null, null);
            db.statePut(ns("event-ids", h(sessionId)), h(e.getId()), Map.of("seq", seq - 1), null, null);
        }
    }

    private boolean idKnown(String sessionId, String eventId) {
        return db.stateGet(ns("event-ids", h(sessionId)), h(eventId)) != null;
    }

    /**
     * Reserves {@code n} sequence numbers and advances the version once, in one compare-and-set
     * of the session document. {@code expected < 0}: any version. Returns the first sequence
     * number, or -1 when the version did not match; throws when the session does not exist.
     */
    private long reserve(String sessionId, int n, long expected) {
        for (int i = 0; i < RETRIES; i++) {
            JsonNode cur = db.stateGet(ns("session"), h(sessionId));
            if (cur == null) {
                throw new IllegalArgumentException("session " + sessionId + " does not exist");
            }
            JsonNode v = cur.path("value");
            if (expected >= 0 && v.path("eventVersion").asLong() != expected) {
                return -1;
            }
            long first = v.path("seq").asLong();
            Map<String, Object> next = new LinkedHashMap<>();
            v.fields().forEachRemaining(f -> next.put(f.getKey(), f.getValue()));
            next.put("seq", first + n);
            next.put("eventVersion", v.path("eventVersion").asLong() + 1);
            try {
                db.statePut(
                        ns("session"),
                        h(sessionId),
                        next,
                        null,
                        cur.path("version").asLong());
                return first;
            } catch (OliviaDbException e) {
                if (!isConflict(e)) {
                    throw e;
                }
            }
        }
        throw new IllegalStateException("session " + sessionId + " is changed faster than it can be appended to");
    }

    @Override
    public void appendEvent(SessionEvent event) {
        String sid = event.getSessionId();
        requireId(sid);
        if (db.stateGet(ns("session"), h(sid)) == null) {
            throw new IllegalArgumentException("session " + sid + " does not exist");
        }
        // The id is claimed first (put if absent): of two appends of one id, one writes.
        try {
            db.statePut(ns("event-ids", h(sid)), h(event.getId()), Map.of("seq", -1), null, 0L);
        } catch (OliviaDbException e) {
            if (isConflict(e)) {
                return; // a retried append: a no-op, the version is not advanced
            }
            throw e;
        }
        long first;
        try {
            first = reserve(sid, 1, -1);
        } catch (RuntimeException e) {
            db.stateDelete(ns("event-ids", h(sid)), h(event.getId()), false);
            throw e;
        }
        writeEvents(sid, first, List.of(event));
    }

    @Override
    public boolean appendEvents(String sessionId, List<SessionEvent> events, long expectedVersion) {
        requireId(sessionId);
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("events must not be empty");
        }
        Set<String> seen = new HashSet<>();
        for (SessionEvent e : events) {
            if (!sessionId.equals(e.getSessionId())) {
                throw new IllegalArgumentException("event " + e.getId() + " belongs to another session");
            }
            if (!seen.add(e.getId())) {
                throw new IllegalArgumentException("event id " + e.getId() + " appears twice");
            }
        }
        if (db.stateGet(ns("session"), h(sessionId)) == null) {
            throw new IllegalArgumentException("session " + sessionId + " does not exist");
        }
        for (SessionEvent e : events) {
            if (idKnown(sessionId, e.getId())) {
                throw new IllegalArgumentException("event id " + e.getId() + " is already in the log");
            }
        }
        long first = reserve(sessionId, events.size(), expectedVersion);
        if (first < 0) {
            return false;
        }
        writeEvents(sessionId, first, events);
        return true;
    }

    @Override
    public long getEventVersion(String sessionId) {
        requireId(sessionId);
        JsonNode d = db.stateGet(ns("session"), h(sessionId));
        return d == null ? 0 : d.path("value").path("eventVersion").asLong();
    }

    @Override
    public List<SessionEvent> findEvents(String sessionId, EventFilter filter) {
        requireId(sessionId);
        List<SessionEvent> all = new ArrayList<>();
        for (JsonNode e : db.stateListAll(ns("events", h(sessionId)), false)) {
            all.add(toEvent(sessionId, e.path("value")));
        }
        return filter.apply(all);
    }
}
