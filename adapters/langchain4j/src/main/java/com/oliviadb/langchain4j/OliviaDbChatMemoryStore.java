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
import java.util.concurrent.CompletableFuture;

/**
 * LangChain4j {@link ChatMemoryStore} (LangChain4j 1.24.1) on OliviaDB agent state: <strong>one
 * document per message</strong>, in the namespace {@code [..namespace, memoryId]}, under keys that
 * are a counter ({@code 000000000001}, ...), so a chat can be longer than a request body (a single
 * message still has to fit the server's body limit, 1 MiB by default).
 *
 * <p>{@code updateMessages} gets the whole list, as the interface defines. It is turned into the
 * writes that are needed: messages already stored are kept, so adding a message is one write,
 * and a window that drops the oldest message is one delete and one write; a list that
 * differs in the middle is rewritten. New messages are written before stale ones are deleted, so
 * a reader sees the old list, then the old list with the new messages, then the new list. A chat
 * has one writer at a time (LangChain4j's memory object does not lock), and the documents of one
 * chat are not changed in one transaction.
 *
 * <p>A chat that an older version of this class stored (one document, key = memory id, in the
 * namespace itself) is read, and replaced by the new layout at the next {@code updateMessages}.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.langchain4j.OliviaDbChatMemoryStore;
 * import java.net.URI;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     var store = new OliviaDbChatMemoryStore(client);
 *     System.out.println(store.getMessages("chat-1"));
 * }
 * }
 */
public class OliviaDbChatMemoryStore implements ChatMemoryStore {
    private static final int KEY_DIGITS = 12;

    private final OliviaDbClient oliviadb;
    private final List<String> ns;

    /** Creates a chat memory store under the default namespace {@code ["langchain4j", "chat-memory"]}. */
    public OliviaDbChatMemoryStore(OliviaDbClient oliviadb) {
        this(oliviadb, List.of("langchain4j", "chat-memory"));
    }

    /** Creates a chat memory store storing each chat under {@code [..namespace, memoryId]}. */
    public OliviaDbChatMemoryStore(OliviaDbClient oliviadb, List<String> namespace) {
        this.oliviadb = oliviadb;
        this.ns = List.copyOf(namespace);
    }

    /**
     * The key of a chat: the memory id as text. Ids {@code 42} (Integer) and {@code "42"} (String)
     * are therefore the same chat, where LangChain4j's in-memory store keeps them apart; use one
     * type of id per store. A null or blank id is refused (the server refuses an empty key).
     */
    private static String key(Object memoryId) {
        String k = memoryId == null ? "" : String.valueOf(memoryId);
        if (k.isBlank()) {
            throw new IllegalArgumentException("memoryId cannot be null or blank");
        }
        return k;
    }

    private List<String> chat(Object memoryId) {
        List<String> n = new ArrayList<>(ns);
        n.add(key(memoryId));
        return n;
    }

    /** One stored message: its key, and its JSON as LangChain4j writes it. */
    private record Stored(String key, String json) {}

    private List<Stored> stored(Object memoryId) {
        List<Stored> out = new ArrayList<>();
        for (JsonNode d : oliviadb.stateListAll(chat(memoryId), false)) {
            out.add(new Stored(
                    d.path("key").asText(), d.path("value").path("message").asText()));
        }
        return out;
    }

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        List<Stored> s = stored(memoryId);
        if (!s.isEmpty()) {
            List<ChatMessage> out = new ArrayList<>(s.size());
            for (Stored m : s) {
                out.add(ChatMessageDeserializer.messageFromJson(m.json()));
            }
            return out;
        }
        // The layout of earlier versions: the whole chat as one document.
        JsonNode d = oliviadb.stateGet(ns, key(memoryId));
        if (d == null) {
            return new ArrayList<>();
        }
        // 0.5.x wrote LangChain4j's JSON as a string; later versions as an array of messages.
        JsonNode m = d.path("value").path("messages");
        return new ArrayList<>(ChatMessageDeserializer.messagesFromJson(m.isTextual() ? m.asText() : m.toString()));
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        List<String> chat = chat(memoryId);
        List<Stored> old = stored(memoryId);
        List<String> next = new ArrayList<>(messages.size());
        for (ChatMessage m : messages) {
            next.add(ChatMessageSerializer.messageToJson(m));
        }
        // The smallest number of messages dropped from the front of the stored list after which
        // what is left matches the start of the new list (a window that slid, an append, a trim).
        int drop = old.size();
        int keep = 0;
        for (int k = 0; k <= old.size(); k++) {
            int m = Math.min(old.size() - k, next.size());
            boolean same = true;
            for (int i = 0; i < m && same; i++) {
                same = old.get(k + i).json().equals(next.get(i));
            }
            if (same && (m > 0 || k == old.size())) {
                drop = k;
                keep = m;
                break;
            }
        }
        long last = 0;
        for (Stored s : old) {
            last = Math.max(last, counter(s.key()));
        }
        for (int i = keep; i < next.size(); i++) {
            last++;
            oliviadb.statePut(Map.of(
                    "namespace",
                    chat,
                    "key",
                    String.format("%0" + KEY_DIGITS + "d", last),
                    "value",
                    Map.of("message", next.get(i)),
                    "index",
                    false));
        }
        for (int i = 0; i < drop; i++) {
            oliviadb.stateDelete(chat, old.get(i).key(), false);
        }
        for (int i = drop + keep; i < old.size(); i++) {
            oliviadb.stateDelete(chat, old.get(i).key(), false);
        }
        if (!old.isEmpty() || !messages.isEmpty()) {
            // A document of the earlier layout is replaced by the messages written above.
            oliviadb.stateDelete(ns, key(memoryId), false);
        }
    }

    @Override
    public void deleteMessages(Object memoryId) {
        for (Stored s : stored(memoryId)) {
            oliviadb.stateDelete(chat(memoryId), s.key(), false);
        }
        oliviadb.stateDelete(ns, key(memoryId), false);
    }

    // The async variants LangChain4j 1.24 calls for AI Service methods that return a
    // CompletableFuture (their defaults return a failed future): run the blocking call on the
    // common pool (OliviaDB/oliviadb#412).
    @Override
    public CompletableFuture<List<ChatMessage>> getMessagesAsync(Object memoryId) {
        return CompletableFuture.supplyAsync(() -> getMessages(memoryId));
    }

    @Override
    public CompletableFuture<Void> updateMessagesAsync(Object memoryId, List<ChatMessage> messages) {
        return CompletableFuture.runAsync(() -> updateMessages(memoryId, messages));
    }

    @Override
    public CompletableFuture<Void> deleteMessagesAsync(Object memoryId) {
        return CompletableFuture.runAsync(() -> deleteMessages(memoryId));
    }

    private static long counter(String key) {
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
