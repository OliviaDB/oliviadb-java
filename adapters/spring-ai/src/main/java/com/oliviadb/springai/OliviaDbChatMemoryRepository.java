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
 * defines. Use it with {@code MessageWindowChatMemory.builder().chatMemoryRepository(...)}.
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
        List<String> out = new ArrayList<>();
        for (JsonNode n : oliviadb.stateNamespaces(root, root.size() + 1, 100000)) {
            out.add(n.get(n.size() - 1).asText());
        }
        return out;
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        List<Message> out = new ArrayList<>();
        String after = null;
        while (true) {
            JsonNode page = oliviadb.stateList(ns(conversationId), after, 500, false);
            for (JsonNode i : page) {
                out.add(toMessage(i.path("value")));
            }
            if (page.size() < 500) {
                return out;
            }
            after = page.get(page.size() - 1).path("key").asText();
        }
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        oliviadb.stateDelete(ns(conversationId), null, true);
        for (Message m : messages) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("type", m.getMessageType().name());
            v.put("text", m.getText());
            v.put("metadata", m.getMetadata());
            oliviadb.stateAppend(ns(conversationId), v);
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
