// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

/**
 * An example Spring AI assistant with its conversation memory and its knowledge base in OliviaDB.
 * The "model" is a stand-in that answers with the best matching policy document (so the
 * example runs without an API key); with Spring AI's ChatClient the same ChatMemory and
 * VectorStore beans are passed to the memory and RAG advisors.
 *
 * <pre>OLIVIADB_SERVER_URL=... OLIVIADB_API_KEY=... (run main)</pre>
 */
public class RefundDesk {
    final ChatMemory memory;
    final VectorStore knowledge;

    RefundDesk(OliviaDbClient oliviadb, List<String> root) {
        memory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(new OliviaDbChatMemoryRepository(oliviadb, root))
                .maxMessages(20)
                .build();
        knowledge =
                new OliviaDbVectorStore(oliviadb, List.of(root.get(0), root.get(1), "kb"), new HashEmbeddingModel());
    }

    void loadPolicies() {
        knowledge.add(List.of(
                Document.builder()
                        .id("p1")
                        .text("Refunds are paid within 30 days of the return.")
                        .metadata(Map.of("topic", "refunds"))
                        .build(),
                Document.builder()
                        .id("p2")
                        .text("Shipping to Bulgaria takes five working days.")
                        .metadata(Map.of("topic", "shipping"))
                        .build()));
    }

    String ask(String conversation, String question) {
        memory.add(conversation, new UserMessage(question));
        List<Document> hits = knowledge.similaritySearch(
                SearchRequest.builder().query(question).topK(1).build());
        String answer = hits.isEmpty()
                ? "I don't know."
                : hits.get(0).getText() + " (" + memory.get(conversation).size() + " messages so far)";
        memory.add(conversation, new AssistantMessage(answer));
        return answer;
    }

    public static void main(String[] args) {
        OliviaDbClient oliviadb = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        RefundDesk d = new RefundDesk(oliviadb, List.of("spring-ai", "example"));
        d.loadPolicies();
        System.out.println(d.ask("c1", "When are refunds paid?"));
        System.out.println(d.ask("c1", "How long is shipping to Bulgaria?"));
    }
}
