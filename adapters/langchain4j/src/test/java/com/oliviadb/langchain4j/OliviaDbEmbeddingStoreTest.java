// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Against a real oliviadb-server: more embeddings than a page of the server holds (1000, spec
 * server-limits.md 9) are searched and removed through the server's cursors.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbEmbeddingStoreTest {
    static OliviaDbClient oliviadb() {
        return OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"))
                .build();
    }

    @Test
    void moreThanAPageOfEmbeddings() {
        OliviaDbEmbeddingStore store = new OliviaDbEmbeddingStore(
                oliviadb(), List.of("lc4j-many", UUID.randomUUID().toString()));
        int n = 1100;
        List<String> ids = new ArrayList<>();
        List<Embedding> embeddings = new ArrayList<>();
        List<TextSegment> segments = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add(String.format("e%04d", i));
            double a = i * 0.001;
            embeddings.add(Embedding.from(new float[] {(float) Math.cos(a), (float) Math.sin(a)}));
            segments.add(TextSegment.from("rule " + i, Metadata.from("country", "BG")));
        }
        store.addAll(ids, embeddings, segments);
        EmbeddingSearchRequest all = EmbeddingSearchRequest.builder()
                .queryEmbedding(Embedding.from(new float[] {1f, 0f}))
                .maxResults(n)
                .build();
        assertEquals(
                ids,
                store.search(all).matches().stream()
                        .map(m -> m.embeddingId())
                        .sorted()
                        .toList());
        store.removeAll(MetadataFilterBuilder.metadataKey("country").isEqualTo("BG"));
        assertTrue(store.search(all).matches().isEmpty());
    }
}
