// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Against a real oliviadb-server: the store's contract and LangChain4j's MessageWindowChatMemory over it. */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbChatMemoryStoreTest {
    static OliviaDbClient oliviadb() {
        return OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
    }

    @Test
    void readmeExample() {
        var client = oliviadb();
        var store = new OliviaDbChatMemoryStore(client);
        var id = UUID.randomUUID().toString();
        store.updateMessages(id, List.of(UserMessage.from("Use email receipts.")));
        assertEquals(List.of(UserMessage.from("Use email receipts.")), store.getMessages(id));
        store.deleteMessages(id);
    }

    @Test
    void storeAndWindowMemory() {
        List<String> ns = List.of("lc4j-chat", UUID.randomUUID().toString());
        OliviaDbChatMemoryStore store = new OliviaDbChatMemoryStore(oliviadb(), ns);
        assertTrue(store.getMessages("u1").isEmpty());
        store.updateMessages(
                "u1", List.of(SystemMessage.from("be brief"), UserMessage.from("hi"), AiMessage.from("hello")));
        List<ChatMessage> got = store.getMessages("u1");
        assertEquals(List.of(SystemMessage.from("be brief"), UserMessage.from("hi"), AiMessage.from("hello")), got);
        store.deleteMessages("u1");
        assertTrue(store.getMessages("u1").isEmpty());
        // MessageWindowChatMemory, then a second memory object (another process) on the same id.
        MessageWindowChatMemory m = MessageWindowChatMemory.builder()
                .id("conv")
                .maxMessages(3)
                .chatMemoryStore(store)
                .build();
        for (int i = 0; i < 5; i++) {
            m.add(UserMessage.from("m" + i));
        }
        MessageWindowChatMemory m2 = MessageWindowChatMemory.builder()
                .id("conv")
                .maxMessages(3)
                .chatMemoryStore(new OliviaDbChatMemoryStore(oliviadb(), ns))
                .build();
        assertEquals(List.of(UserMessage.from("m2"), UserMessage.from("m3"), UserMessage.from("m4")), m2.messages());
    }
}
