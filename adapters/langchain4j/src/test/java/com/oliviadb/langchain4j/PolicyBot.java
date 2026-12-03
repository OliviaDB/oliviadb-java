// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2q.AllMiniLmL6V2QuantizedEmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import java.net.URI;
import java.util.List;

/**
 * An example LangChain4j assistant: chat memory and a RAG knowledge base in OliviaDB, with
 * LangChain4j's local all-MiniLM-L6-v2 embedding model. The reply is the retrieved passage
 * (a stand-in for a chat model, so it runs offline); with AiServices the same
 * ChatMemoryProvider and ContentRetriever are passed to the service builder.
 */
public class PolicyBot {
    static final EmbeddingModel MODEL = new AllMiniLmL6V2QuantizedEmbeddingModel();
    final OliviaDbEmbeddingStore kb;
    final OliviaDbChatMemoryStore chats;

    PolicyBot(OliviaDbClient oliviadb, List<String> root) {
        kb = new OliviaDbEmbeddingStore(oliviadb, List.of(root.get(0), root.get(1), "kb"));
        chats = new OliviaDbChatMemoryStore(oliviadb, List.of(root.get(0), root.get(1), "chats"));
    }

    void load() {
        for (String t : List.of(
                "Refunds are paid within 30 days of the return.", "Shipping to Bulgaria takes five working days.")) {
            TextSegment s = TextSegment.from(t, new Metadata().put("source", "policy"));
            kb.add(MODEL.embed(s).content(), s);
        }
    }

    String ask(String user, String question) {
        MessageWindowChatMemory memory = MessageWindowChatMemory.builder()
                .id(user)
                .maxMessages(20)
                .chatMemoryStore(chats)
                .build();
        memory.add(UserMessage.from(question));
        List<Content> hits = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(kb)
                .embeddingModel(MODEL)
                .maxResults(1)
                .build()
                .retrieve(Query.from(question));
        String answer = hits.isEmpty()
                ? "I don't know."
                : hits.get(0).textSegment().text() + " (" + memory.messages().size() + " messages so far)";
        memory.add(AiMessage.from(answer));
        return answer;
    }

    public static void main(String[] args) {
        OliviaDbClient oliviadb = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
        PolicyBot b = new PolicyBot(oliviadb, List.of("langchain4j", "example"));
        b.load();
        System.out.println(b.ask("u1", "When do I get my money back?"));
    }
}
