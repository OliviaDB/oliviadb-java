// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * Spring AI {@link ChatMemoryRepository} (Spring AI 2.1.0) on OliviaDB agent state: each
 * conversation is a namespace of messages in order ({type, text, metadata}), as Spring AI's
 * JDBC repository keeps them; {@code saveAll} replaces the conversation, as the interface
 * defines (as one step for readers: see {@link #saveAll}). Use it with {@code MessageWindowChatMemory.builder().chatMemoryRepository(...)}.
 */
public class OliviaDbChatMemoryRepository implements ChatMemoryRepository {
    private final OliviaDbClient oliviadb;
    private final List<String> root;

    public OliviaDbChatMemoryRepository(OliviaDbClient oliviadb) {
        this(oliviadb, List.of("spring-ai", "chat-memory"));
    }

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
     * generation is removed afterwards; one left by a save that failed before the pointer is
     * removed by the next {@code deleteByConversationId}.
     */
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        String previous = currentGeneration(conversationId);
        String gen = "g-" + java.util.UUID.randomUUID();
        for (Message m : messages) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("type", m.getMessageType().name());
            v.put("text", m.getText());
            v.put("metadata", m.getMetadata());
            oliviadb.stateAppend(generation(conversationId, gen), v);
        }
        oliviadb.statePut(ns(conversationId), CURRENT, Map.of("generation", gen), null, null);
        if (previous != null) {
            oliviadb.stateDelete(generation(conversationId, previous), null, true);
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

    @Override
    public void deleteByConversationId(String conversationId) {
        oliviadb.stateDelete(ns(conversationId), null, true);
    }

    private static Message toMessage(JsonNode v) {
        String text = v.path("text").asText("");
        return switch (MessageType.valueOf(v.path("type").asText("USER"))) {
            case ASSISTANT -> new AssistantMessage(text);
            case SYSTEM -> new SystemMessage(text);
            case USER -> new UserMessage(text);
            case TOOL ->
                throw new IllegalStateException(
                        "tool response messages are not kept by this repository (as in Spring AI's JDBC repository)");
        };
    }
}
