// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionTextParser;

/** Against a real oliviadb-server named by OLIVIADB_SERVER_URL and OLIVIADB_API_KEY. */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbSpringAiTest {
    static OliviaDbClient oliviadb() {
        return OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
    }

    static List<String> root() {
        return List.of("spring-ai-test", UUID.randomUUID().toString());
    }

    @Test
    void readmeExample() {
        var client = oliviadb();
        var repository = new OliviaDbChatMemoryRepository(client);
        var id = UUID.randomUUID().toString();
        repository.saveAll(id, List.of(new UserMessage("Use email receipts.")));
        assertEquals(
                "Use email receipts.",
                repository.findByConversationId(id).get(0).getText());
        repository.deleteByConversationId(id);
    }

    /**
     * #167: {@code saveAll} replaces the conversation as one step. Six parallel calls of three
     * messages each used to leave 15 to 18 interleaved messages (delete, then appends).
     */
    @Test
    void parallelSaveAllLeavesOneCompleteList() throws Exception {
        List<String> root = root();
        OliviaDbChatMemoryRepository repo = new OliviaDbChatMemoryRepository(oliviadb(), root);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            List<java.util.concurrent.Future<?>> fs = new java.util.ArrayList<>();
            for (int w = 0; w < 6; w++) {
                int writer = w;
                fs.add(pool.submit(() -> repo.saveAll(
                        "shared",
                        List.of(
                                new UserMessage("w" + writer + "-a"),
                                new AssistantMessage("w" + writer + "-b"),
                                new UserMessage("w" + writer + "-c")))));
            }
            for (var f : fs) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        List<String> got = repo.findByConversationId("shared").stream()
                .map(Message::getText)
                .toList();
        assertEquals(3, got.size(), got.toString());
        String w = got.get(0).substring(0, 2);
        assertEquals(List.of(w + "-a", w + "-b", w + "-c"), got);
        // Only the generation the pointer names is left (and the pointer): no leaked messages.
        repo.saveAll("shared", List.of(new UserMessage("last")));
        assertEquals(
                List.of("last"),
                repo.findByConversationId("shared").stream()
                        .map(Message::getText)
                        .toList());
        repo.deleteByConversationId("shared");
        assertTrue(repo.findByConversationId("shared").isEmpty());
    }

    /** A conversation written before generations (messages in the namespace itself) is read, then replaced. */
    @Test
    void aConversationWrittenBeforeGenerationsIsReadAndReplaced() {
        List<String> root = root();
        OliviaDbClient client = oliviadb();
        OliviaDbChatMemoryRepository repo = new OliviaDbChatMemoryRepository(client, root);
        List<String> ns = new java.util.ArrayList<>(root);
        ns.add("old");
        client.stateAppend(ns, Map.of("type", "USER", "text", "before", "metadata", Map.of()));
        assertEquals(
                List.of("before"),
                repo.findByConversationId("old").stream().map(Message::getText).toList());
        repo.saveAll("old", List.of(new UserMessage("after")));
        assertEquals(
                List.of("after"),
                repo.findByConversationId("old").stream().map(Message::getText).toList());
        assertEquals(List.of("old"), repo.findConversationIds());
    }

    @Test
    void chatMemoryRepositoryAndWindow() {
        List<String> root = root();
        OliviaDbChatMemoryRepository repo = new OliviaDbChatMemoryRepository(oliviadb(), root);
        repo.saveAll(
                "c1", List.of(new SystemMessage("be brief"), new UserMessage("hi"), new AssistantMessage("hello")));
        List<Message> got = repo.findByConversationId("c1");
        assertEquals(
                List.of("be brief", "hi", "hello"),
                got.stream().map(Message::getText).toList());
        assertInstanceOf(SystemMessage.class, got.get(0));
        assertInstanceOf(AssistantMessage.class, got.get(2));
        repo.saveAll("c1", List.of(new UserMessage("replaced"))); // saveAll replaces
        assertEquals(
                List.of("replaced"),
                repo.findByConversationId("c1").stream().map(Message::getText).toList());
        repo.saveAll("c2", List.of(new UserMessage("x")));
        assertEquals(List.of("c1", "c2"), repo.findConversationIds());
        repo.deleteByConversationId("c1");
        assertTrue(repo.findByConversationId("c1").isEmpty());
        // Spring AI's MessageWindowChatMemory over the repository, across objects.
        ChatMemory m = MessageWindowChatMemory.builder()
                .chatMemoryRepository(repo)
                .maxMessages(3)
                .build();
        for (int i = 0; i < 5; i++) {
            m.add("w", List.of(new UserMessage("m" + i)));
        }
        ChatMemory m2 = MessageWindowChatMemory.builder()
                .chatMemoryRepository(new OliviaDbChatMemoryRepository(oliviadb(), root))
                .maxMessages(3)
                .build();
        assertEquals(
                List.of("m2", "m3", "m4"),
                m2.get("w").stream().map(Message::getText).toList());
    }

    List<Document> docs() {
        return List.of(
                Document.builder()
                        .id("d1")
                        .text("Refunds are paid within 30 days of the return.")
                        .metadata(Map.of("country", "BG", "year", 2020))
                        .build(),
                Document.builder()
                        .id("d2")
                        .text("Shipping to Bulgaria takes five working days.")
                        .metadata(Map.of("country", "BG", "year", 2023))
                        .build(),
                Document.builder()
                        .id("d3")
                        .text("Refunds in the Netherlands are paid within 14 days.")
                        .metadata(Map.of("country", "NL", "year", 2024))
                        .build());
    }

    @Test
    void vectorStoreWithEmbeddingModel() {
        OliviaDbVectorStore vs = new OliviaDbVectorStore(oliviadb(), root(), new HashEmbeddingModel());
        vs.add(docs());
        List<Document> r = vs.similaritySearch(SearchRequest.builder()
                .query("refunds paid after the return")
                .topK(2)
                .build());
        assertEquals("d1", r.get(0).getId());
        assertNotNull(r.get(0).getScore());
        assertEquals("BG", r.get(0).getMetadata().get("country"));
        FilterExpressionTextParser p = new FilterExpressionTextParser();
        assertEquals(
                List.of("d3"),
                vs
                        .similaritySearch(SearchRequest.builder()
                                .query("refunds")
                                .topK(5)
                                .filterExpression(p.parse("country == 'NL'"))
                                .build())
                        .stream()
                        .map(Document::getId)
                        .toList());
        assertEquals(
                List.of("d2", "d3"),
                sorted(vs.similaritySearch(SearchRequest.builder()
                        .query("refunds shipping")
                        .topK(5)
                        .filterExpression(p.parse("year >= 2021 && (country == 'BG' || country == 'NL')"))
                        .build())));
        assertEquals(
                List.of("d1", "d2"),
                sorted(vs.similaritySearch(SearchRequest.builder()
                        .query("refunds shipping")
                        .topK(5)
                        .filterExpression(p.parse("country in ['BG']"))
                        .build())));
        assertEquals(
                List.of("d3"),
                sorted(vs.similaritySearch(SearchRequest.builder()
                        .query("refunds shipping")
                        .topK(5)
                        .filterExpression(p.parse("NOT(country == 'BG')"))
                        .build())));
        assertTrue(vs.similaritySearch(SearchRequest.builder()
                        .query("refunds")
                        .topK(5)
                        .similarityThreshold(0.999)
                        .build())
                .isEmpty());
        vs.delete(p.parse("country == 'BG' && year < 2021"));
        vs.delete(List.of("d3"));
        assertEquals(
                List.of("d2"),
                sorted(vs.similaritySearch(SearchRequest.builder()
                        .query("refunds shipping")
                        .topK(5)
                        .build())));
    }

    @Test
    void vectorStoreWithServerRanking() {
        OliviaDbVectorStore vs = new OliviaDbVectorStore(oliviadb(), root());
        vs.add(docs());
        assertEquals(
                "d2",
                vs.similaritySearch(SearchRequest.builder()
                                .query("shipping Bulgaria")
                                .topK(1)
                                .build())
                        .get(0)
                        .getId());
    }

    /** OliviaDB/oliviadb#167: server ranking scores are near 0.03, a threshold of 0.5 cut everything. */
    @Test
    void similarityThresholdWithServerRankingIsRelativeToTheBestHit() {
        OliviaDbVectorStore vs = new OliviaDbVectorStore(oliviadb(), root());
        vs.add(docs());
        List<Document> all = vs.similaritySearch(
                SearchRequest.builder().query("shipping Bulgaria").topK(5).build());
        assertTrue(all.size() >= 2);
        assertEquals("d2", all.get(0).getId());
        List<Document> mid = vs.similaritySearch(SearchRequest.builder()
                .query("shipping Bulgaria")
                .topK(5)
                .similarityThreshold(0.5)
                .build());
        assertEquals(List.of("d2"), mid.stream().map(Document::getId).toList());
        assertTrue(mid.get(0).getScore() >= 0.5);
        List<Document> refundsMid = vs.similaritySearch(SearchRequest.builder()
                .query("refunds")
                .topK(5)
                .similarityThreshold(0.5)
                .build());
        assertEquals(List.of("d1", "d3"), sorted(refundsMid));
        List<Document> top = vs.similaritySearch(SearchRequest.builder()
                .query("shipping Bulgaria")
                .topK(5)
                .similarityThreshold(1.0)
                .build());
        assertEquals(List.of("d2"), top.stream().map(Document::getId).toList());
        assertEquals(1.0, top.get(0).getScore(), 1e-9);
    }

    /** OliviaDB/oliviadb#167: the store [a, b] does not return the documents of [a, b, c]. */
    @Test
    void aStoreDoesNotSeeTheStoresNestedBelowIt() {
        List<String> root = root();
        OliviaDbVectorStore outer = new OliviaDbVectorStore(oliviadb(), root);
        OliviaDbVectorStore inner = new OliviaDbVectorStore(oliviadb(), List.of(root.get(0), root.get(1), "other"));
        outer.add(List.of(new Document("o1", "refund policy of the shop", Map.of())));
        inner.add(List.of(
                new Document("n1", "refund policy nested one", Map.of()),
                new Document("n2", "refund policy nested two", Map.of())));
        var request = SearchRequest.builder().query("refund policy").topK(1).build();
        assertEquals(
                List.of("o1"),
                outer.similaritySearch(request).stream().map(Document::getId).toList());
        assertEquals(
                List.of("o1"),
                outer
                        .similaritySearch(SearchRequest.builder()
                                .query("refund policy")
                                .topK(5)
                                .build())
                        .stream()
                        .map(Document::getId)
                        .toList());
        outer.delete(List.of("o1"));
        assertEquals(
                2,
                inner.similaritySearch(
                                SearchRequest.builder().query("refund").topK(5).build())
                        .size());
    }

    @Test
    void moreThanAPageOfConversationsMessagesAndDocuments() {
        // More than a page of the server holds (1000, spec server-limits.md 9): every
        // conversation, message and document is reached through the server's cursors.
        List<String> root = root();
        OliviaDbChatMemoryRepository repo = new OliviaDbChatMemoryRepository(oliviadb(), root);
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 1100; i++) {
            String id = String.format("c%04d", i);
            repo.saveAll(id, List.of(new UserMessage("x")));
            ids.add(id);
        }
        assertEquals(ids, repo.findConversationIds());
        List<Message> many = new java.util.ArrayList<>();
        for (int i = 0; i < 2500; i++) {
            many.add(new UserMessage("m" + i));
        }
        repo.saveAll("big", many);
        assertEquals(
                many.stream().map(Message::getText).toList(),
                repo.findByConversationId("big").stream().map(Message::getText).toList());

        OliviaDbVectorStore vs = new OliviaDbVectorStore(oliviadb(), root(), new HashEmbeddingModel());
        List<Document> docs = new java.util.ArrayList<>();
        for (int i = 0; i < 1100; i++) {
            docs.add(Document.builder()
                    .id(String.format("d%04d", i))
                    .text("refund rule " + i)
                    .metadata(Map.of("country", "BG"))
                    .build());
        }
        vs.add(docs);
        assertEquals(
                1100,
                vs.similaritySearch(SearchRequest.builder()
                                .query("refund rule")
                                .topK(1100)
                                .build())
                        .size());
        vs.delete(new FilterExpressionTextParser().parse("country == 'BG'"));
        assertTrue(vs.similaritySearch(
                        SearchRequest.builder().query("refund rule").topK(5).build())
                .isEmpty());
    }

    static List<String> sorted(List<Document> d) {
        return d.stream().map(Document::getId).sorted().toList();
    }

    @Test
    void exampleAssistantAcrossProcesses() {
        List<String> root = root();
        RefundDesk d = new RefundDesk(oliviadb(), root);
        d.loadPolicies();
        assertEquals(
                "Refunds are paid within 30 days of the return. (1 messages so far)",
                d.ask("c1", "When are refunds paid?"));
        RefundDesk d2 = new RefundDesk(oliviadb(), root); // another process
        assertEquals(
                "Shipping to Bulgaria takes five working days. (3 messages so far)",
                d2.ask("c1", "How long is shipping to Bulgaria?"));
    }
}
