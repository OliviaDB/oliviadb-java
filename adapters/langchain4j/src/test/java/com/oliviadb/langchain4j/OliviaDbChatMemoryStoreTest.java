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
    void asyncAiServiceMethodsWork() throws Exception {
        // OliviaDB/oliviadb#412: LangChain4j 1.24 calls the async variants for CompletableFuture methods.
        var store = new OliviaDbChatMemoryStore(
                oliviadb(), List.of("lc4j-chat", UUID.randomUUID().toString()));
        store.updateMessagesAsync("a", List.of(UserMessage.from("hi"))).get();
        assertEquals(
                List.of(UserMessage.from("hi")), store.getMessagesAsync("a").get());
        store.deleteMessagesAsync("a").get();
        assertTrue(store.getMessagesAsync("a").get().isEmpty());
    }

    @Test
    void aChatOfQuotesIsNotEscapedTwice() {
        // OliviaDB/oliviadb#268: 400 messages of 1,000 quotes were refused (413) when the messages were a JSON
        // string inside the document (257 fit); as an array each quote is 2 bytes in the body, not 4.
        var store = new OliviaDbChatMemoryStore(
                oliviadb(), List.of("lc4j-chat", UUID.randomUUID().toString()));
        List<ChatMessage> chat = new java.util.ArrayList<>();
        for (int i = 0; i < 400; i++) {
            chat.add(UserMessage.from("\"".repeat(1000)));
        }
        store.updateMessages("q", chat);
        assertEquals(chat, store.getMessages("q"));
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

    @Test
    void aChatLongerThanARequestBodyIsStoredOneDocumentPerMessage() {
        List<String> ns = List.of("lc4j-chat-long", UUID.randomUUID().toString());
        var client = oliviadb();
        OliviaDbChatMemoryStore store = new OliviaDbChatMemoryStore(client, ns);
        // 1200 messages of 1000 characters: 1.2 MB, above the 1 MiB request body limit that the
        // one-document layout failed with (413).
        List<ChatMessage> chat = new java.util.ArrayList<>();
        for (int i = 0; i < 1200; i++) {
            chat.add(UserMessage.from(i + ":" + "x".repeat(1000)));
        }
        store.updateMessages("long", chat);
        assertEquals(chat, store.getMessages("long"));
        // One document per message.
        long n = 0;
        for (var ignored : client.stateListAll(List.of(ns.get(0), ns.get(1), "long"), false)) {
            n++;
        }
        assertEquals(1200, n);
        // An append writes the new message only; the older ones keep their documents.
        var before = client.stateGet(List.of(ns.get(0), ns.get(1), "long"), "000000000001");
        chat.add(AiMessage.from("last"));
        store.updateMessages("long", chat);
        assertEquals(chat, store.getMessages("long"));
        var after = client.stateGet(List.of(ns.get(0), ns.get(1), "long"), "000000000001");
        assertEquals(before.path("version"), after.path("version"), "the first message was not rewritten");
        store.deleteMessages("long");
        assertTrue(store.getMessages("long").isEmpty());
    }

    @Test
    void aSlidingWindowDeletesTheOldestAndAChangeInTheMiddleIsRewritten() {
        List<String> ns = List.of("lc4j-chat-slide", UUID.randomUUID().toString());
        OliviaDbChatMemoryStore store = new OliviaDbChatMemoryStore(oliviadb(), ns);
        List<ChatMessage> a = List.of(UserMessage.from("1"), AiMessage.from("2"), UserMessage.from("3"));
        store.updateMessages("c", a);
        List<ChatMessage> b = List.of(AiMessage.from("2"), UserMessage.from("3"), AiMessage.from("4"));
        store.updateMessages("c", b);
        assertEquals(b, store.getMessages("c"));
        List<ChatMessage> c = List.of(AiMessage.from("2"), UserMessage.from("changed"), AiMessage.from("4"));
        store.updateMessages("c", c);
        assertEquals(c, store.getMessages("c"));
        store.updateMessages("c", List.of());
        assertTrue(store.getMessages("c").isEmpty());
        store.updateMessages("c", List.of(UserMessage.from("again")));
        assertEquals(List.of(UserMessage.from("again")), store.getMessages("c"));
    }

    @Test
    void aChatStoredAsOneDocumentByEarlierVersionsIsReadAndReplaced() {
        List<String> ns = List.of("lc4j-chat-legacy", UUID.randomUUID().toString());
        var client = oliviadb();
        List<ChatMessage> old = List.of(UserMessage.from("old"), AiMessage.from("reply"));
        client.statePut(java.util.Map.of(
                "namespace",
                ns,
                "key",
                "legacy",
                "value",
                java.util.Map.of("messages", dev.langchain4j.data.message.ChatMessageSerializer.messagesToJson(old)),
                "index",
                false));
        OliviaDbChatMemoryStore store = new OliviaDbChatMemoryStore(client, ns);
        assertEquals(old, store.getMessages("legacy"));
        List<ChatMessage> next = List.of(UserMessage.from("old"), AiMessage.from("reply"), UserMessage.from("new"));
        store.updateMessages("legacy", next);
        assertEquals(next, store.getMessages("legacy"));
        assertNull(client.stateGet(ns, "legacy"), "the earlier document is gone");
    }

    /** OliviaDB/oliviadb#413: a blank id says so; ids 42 and "42" are one chat (documented on the store). */
    @Test
    void aBlankMemoryIdIsRefusedAndTheIdIsKeyedAsText() {
        var store = new OliviaDbChatMemoryStore(
                oliviadb(), List.of("lc4j-chat", UUID.randomUUID().toString()));
        assertThrows(IllegalArgumentException.class, () -> store.getMessages(""));
        assertThrows(IllegalArgumentException.class, () -> store.updateMessages(null, List.of(UserMessage.from("x"))));
        store.updateMessages(42, List.of(UserMessage.from("hi")));
        assertEquals(List.of(UserMessage.from("hi")), store.getMessages("42"));
    }
}
