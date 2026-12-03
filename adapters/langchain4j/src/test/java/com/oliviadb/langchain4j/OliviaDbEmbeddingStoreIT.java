// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2q.AllMiniLmL6V2QuantizedEmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.EmbeddingStoreWithFilteringIT;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * LangChain4j's own conformance suite for embedding stores (langchain4j-core 1.24.1 test jar:
 * EmbeddingStoreWithFilteringIT, which includes EmbeddingStoreIT and the store tests without
 * metadata), run against OliviaDB through OliviaDbEmbeddingStore.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbEmbeddingStoreIT extends EmbeddingStoreWithFilteringIT {
    static final EmbeddingModel MODEL = new AllMiniLmL6V2QuantizedEmbeddingModel();
    final EmbeddingStore<TextSegment> store = new OliviaDbEmbeddingStore(
            OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                    .apiKey(System.getenv("OLIVIADB_API_KEY"))
                    .build(),
            List.of("lc4j-it", UUID.randomUUID().toString()));

    @Override
    protected EmbeddingStore<TextSegment> embeddingStore() {
        return store;
    }

    @Override
    protected EmbeddingModel embeddingModel() {
        return MODEL;
    }

    @Override
    protected boolean supportsContains() {
        return true;
    }

    @Override
    protected void clearStore() {
        store.removeAll();
    }
}
