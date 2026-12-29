// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;

/**
 * Spring AI {@link ChatMemoryRepository} (Spring AI 2.1.0) on OliviaDB agent state: each
 * conversation is a namespace of messages in order ({type, text, metadata}), as Spring AI's
 * JDBC repository keeps them; {@code saveAll} replaces the conversation, as the interface
 * defines (as one step for readers: see {@link #saveAll}). Use it with {@code MessageWindowChatMemory.builder().chatMemoryRepository(...)}.
 */
public class OliviaDbChatMemoryRepository implements ChatMemoryRepository {
    private final OliviaDbClient oliviadb;
    private final List<String> root;

    /** Creates a chat memory repository under the default root namespace {@code ["spring-ai", "chat-memory"]}. */
    public OliviaDbChatMemoryRepository(OliviaDbClient oliviadb) {
        this(oliviadb, List.of("spring-ai", "chat-memory"));
    }

    /** Creates a chat memory repository storing conversations under the given root namespace. */
    public OliviaDbChatMemoryRepository(OliviaDbClient oliviadb, List<String> root) {
        this.oliviadb = oliviadb;
        this.root = List.copyOf(root);
    }

    private List<String> ns(String conversationId) {
        List<String> n = new ArrayList<>(root);
        n.add(conversationId);
        return n;
    }

    @Override
    public List<String> findConversationIds() {
        // In pages of 1000 (the server's largest, spec server-limits.md 9), following its cursors.
        List<String> out = new ArrayList<>();
        for (JsonNode n : oliviadb.stateNamespacesAll(root, root.size() + 1)) {
            out.add(n.get(n.size() - 1).asText());
        }
        return out;
    }

    /** The key of the pointer document in the conversation's namespace: the generation to read. */
    private static final String CURRENT = "current";

    private List<String> generation(String conversationId, String generation) {
        List<String> n = ns(conversationId);
        n.add(generation);
        return n;
    }

    private String currentGeneration(String conversationId) {
        JsonNode p = oliviadb.stateGet(ns(conversationId), CURRENT);
        return p == null ? null : p.path("value").path("generation").asText(null);
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        // A reader that finds the generation it was pointed to gone (a save finished and removed
        // it) reads again from the new pointer.
        for (int attempt = 0; attempt < 5; attempt++) {
            String gen = currentGeneration(conversationId);
            List<Message> out = new ArrayList<>();
            if (gen == null) {
                // Conversations written before generations: the messages are in the namespace itself.
                for (JsonNode i : oliviadb.stateListAll(ns(conversationId), false)) {
                    out.add(toMessage(i.path("value")));
                }
                return out;
            }
            for (JsonNode i : oliviadb.stateListAll(generation(conversationId, gen), false)) {
                out.add(toMessage(i.path("value")));
            }
            if (gen.equals(currentGeneration(conversationId))) {
                return out;
            }
        }
        throw new IllegalStateException("conversation " + conversationId + " is replaced faster than it can be read");
    }

    /**
     * Replaces the conversation as one step for readers: the messages are written to a new
     * generation (a namespace under the conversation), and one write of the pointer document makes
     * it the conversation. Parallel {@code saveAll} calls each leave one complete list (the last
     * pointer wins), never a mixture, and a reader sees the old list or the new one. The previous
     * generation is removed afterwards; one of a save that failed before the pointer is
     * removed by that save itself (best effort; if the removal fails too, a later save sweeps it).
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        requireId(conversationId);
        String previous = currentGeneration(conversationId);
        String gen = "g-" + System.currentTimeMillis() + "-" + java.util.UUID.randomUUID();
        try {
            for (Message m : messages) {
                // Tool responses and the assistant messages that call tools cannot be read back as
                // plain text messages: they are not stored (OliviaDB/oliviadb#408), so that a
                // conversation that used a tool stays readable.
                if (m.getMessageType() == MessageType.TOOL || (m instanceof AssistantMessage a && a.hasToolCalls())) {
                    continue;
                }
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("type", m.getMessageType().name());
                v.put("text", m.getText());
                v.put("metadata", m.getMetadata());
                List<Map<String, Object>> media = new ArrayList<>();
                if (m instanceof org.springframework.ai.content.MediaContent mc) {
                    for (Media x : mc.getMedia()) {
                        media.add(mediaToMap(x));
                    }
                }
                if (!media.isEmpty()) {
                    v.put("media", media);
                }
                oliviadb.stateAppend(generation(conversationId, gen), v);
            }
        } catch (RuntimeException | Error e) {
            // A save that fails before its pointer is written removes the generation it began
            // (OliviaDB/oliviadb#410); the old list stays the conversation.
            try {
                oliviadb.stateDelete(generation(conversationId, gen), null, true);
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
        oliviadb.statePut(ns(conversationId), CURRENT, Map.of("generation", gen), null, null);
        if (previous != null) {
            oliviadb.stateDelete(generation(conversationId, previous), null, true);
            sweep(conversationId, gen);
        } else {
            // The messages of a conversation written before generations are items of the namespace.
            List<String> legacy = new ArrayList<>();
            for (JsonNode i : oliviadb.stateListAll(ns(conversationId), false)) {
                String key = i.path("key").asText("");
                if (!key.equals(CURRENT)) {
                    legacy.add(key);
                }
            }
            for (String key : legacy) {
                oliviadb.stateDelete(ns(conversationId), key, false);
            }
        }
    }

    /** A JSON value as the plain Java value Spring AI's in-memory repository keeps (numbers, text, lists, maps). */
    private static Object plain(JsonNode n) {
        if (n.isIntegralNumber()) {
            return n.canConvertToInt() ? (Object) n.intValue() : (Object) n.longValue();
        }
        if (n.isNumber()) {
            return n.doubleValue();
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        if (n.isNull()) {
            return null;
        }
        if (n.isArray() || n.isObject()) {
            return new com.fasterxml.jackson.databind.ObjectMapper().convertValue(n, Object.class);
        }
        return n.asText();
    }

    private Duration orphanGrace = Duration.ofMinutes(5);

    /**
     * How old another generation of a conversation must be before {@code saveAll} removes it as
     * an orphan (default 5 minutes). Parallel saves each read the generation current when they
     * began and remove only that one, so the others stay behind; a save that failed before its
     * pointer leaves one too. A generation younger than this may belong to a save still writing,
     * and is left alone. Zero removes every other generation at once (only safe without parallel
     * saves of one conversation).
     */
    public OliviaDbChatMemoryRepository orphanGrace(Duration grace) {
        this.orphanGrace = grace;
        return this;
    }

    /** Removes the generations of the conversation other than {@code keep} that are older than the grace. */
    private void sweep(String conversationId, String keep) {
        long oldest = System.currentTimeMillis() - orphanGrace.toMillis();
        for (JsonNode n : oliviadb.stateNamespacesAll(ns(conversationId), root.size() + 2)) {
            String g = n.get(n.size() - 1).asText();
            if (n.size() != root.size() + 2 || !g.startsWith("g-") || g.equals(keep)) {
                continue;
            }
            String[] parts = g.split("-", 3);
            long at = 0; // a generation of before the time stamp: not a save in progress of this version
            if (parts.length == 3) {
                try {
                    at = Long.parseLong(parts[1]);
                } catch (NumberFormatException e) {
                    at = 0;
                }
            }
            if (at <= oldest) {
                oliviadb.stateDelete(generation(conversationId, g), null, true);
            }
        }
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        requireId(conversationId);
        oliviadb.stateDelete(ns(conversationId), null, true);
    }

    private static void requireId(String conversationId) {
        // A null id would make the namespace the root: a prefix delete would remove every
        // conversation of the repository (OliviaDB/oliviadb#407).
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId cannot be null or blank");
        }
    }

    /** A media item as a document: its type, id and name, and its data as a URI, text or base64 bytes. */
    private static Map<String, Object> mediaToMap(Media x) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("mimeType", x.getMimeType().toString());
        if (x.getId() != null) {
            o.put("id", x.getId());
        }
        if (x.getName() != null) {
            o.put("name", x.getName());
        }
        Object d = x.getData();
        if (d instanceof URI u) {
            o.put("uri", u.toString());
        } else if (d instanceof java.net.URL u) {
            o.put("uri", u.toString());
        } else if (d instanceof String t) {
            o.put("text", t);
        } else {
            o.put("base64", Base64.getEncoder().encodeToString(x.getDataAsByteArray()));
        }
        return o;
    }

    private static Media mediaFrom(JsonNode o) {
        Media.Builder b =
                Media.builder().mimeType(MimeType.valueOf(o.path("mimeType").asText()));
        if (o.hasNonNull("id")) {
            b.id(o.path("id").asText());
        }
        if (o.hasNonNull("name")) {
            b.name(o.path("name").asText());
        }
        if (o.hasNonNull("uri")) {
            b.data(URI.create(o.path("uri").asText()));
        } else if (o.hasNonNull("text")) {
            b.data(o.path("text").asText());
        } else {
            b.data(Base64.getDecoder().decode(o.path("base64").asText()));
        }
        return b.build();
    }

    private static Message toMessage(JsonNode v) {
        String text = v.path("text").asText("");
        Map<String, Object> metadata = new LinkedHashMap<>();
        v.path("metadata").fields().forEachRemaining(e -> {
            Object o = plain(e.getValue());
            if (o != null) {
                metadata.put(e.getKey(), o);
            }
        });
        List<Media> media = new ArrayList<>();
        for (JsonNode o : v.path("media")) {
            media.add(mediaFrom(o));
        }
        return switch (MessageType.valueOf(v.path("type").asText("USER"))) {
            case ASSISTANT ->
                AssistantMessage.builder()
                        .content(text)
                        .properties(metadata)
                        .media(media)
                        .build();
            case SYSTEM -> SystemMessage.builder().text(text).metadata(metadata).build();
            case USER ->
                UserMessage.builder().text(text).metadata(metadata).media(media).build();
            case TOOL ->
                throw new IllegalStateException(
                        "tool response messages are not kept by this repository (as in Spring AI's JDBC repository)");
        };
    }
}
