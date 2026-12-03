// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * LangChain4j {@link ChatMemoryStore} (LangChain4j 1.24.1) on OliviaDB agent state: the messages
 * of a memory id are one document (LangChain4j's own JSON form of the messages), replaced by
 * {@code updateMessages} as the interface defines.
 */
public class OliviaDbChatMemoryStore implements ChatMemoryStore {
    private final OliviaDbClient oliviadb;
    private final List<String> ns;

    public OliviaDbChatMemoryStore(OliviaDbClient oliviadb) {
        this(oliviadb, List.of("langchain4j", "chat-memory"));
    }

    public OliviaDbChatMemoryStore(OliviaDbClient oliviadb, List<String> namespace) {
        this.oliviadb = oliviadb;
        this.ns = List.copyOf(namespace);
    }

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        JsonNode d = oliviadb.stateGet(ns, String.valueOf(memoryId));
        if (d == null) {
            return new ArrayList<>();
        }
        return new ArrayList<>(ChatMessageDeserializer.messagesFromJson(
                d.path("value").path("messages").asText()));
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        oliviadb.statePut(Map.of(
                "namespace",
                ns,
                "key",
                String.valueOf(memoryId),
                "value",
                Map.of("messages", ChatMessageSerializer.messagesToJson(messages)),
                "index",
                false));
    }

    @Override
    public void deleteMessages(Object memoryId) {
        oliviadb.stateDelete(ns, String.valueOf(memoryId), false);
    }
}
