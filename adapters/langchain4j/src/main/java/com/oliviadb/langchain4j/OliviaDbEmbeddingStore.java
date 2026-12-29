// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.RelevanceScore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.ContainsString;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsGreaterThan;
import dev.langchain4j.store.embedding.filter.comparison.IsGreaterThanOrEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsIn;
import dev.langchain4j.store.embedding.filter.comparison.IsLessThan;
import dev.langchain4j.store.embedding.filter.comparison.IsLessThanOrEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsNotEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsNotIn;
import dev.langchain4j.store.embedding.filter.logical.And;
import dev.langchain4j.store.embedding.filter.logical.Not;
import dev.langchain4j.store.embedding.filter.logical.Or;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * LangChain4j {@link EmbeddingStore} of {@link TextSegment}s (LangChain4j 1.24.1) on OliviaDB agent
 * state: one document per embedding (the vector, the segment's text, its metadata and their
 * Java types), searched by cosine similarity in OliviaDB and scored as LangChain4j scores
 * ({@link RelevanceScore#fromCosineSimilarity}). Metadata filters are translated to OliviaDB's
 * filter (equality, ranges, sets, substring, AND/OR/NOT).
 */
public class OliviaDbEmbeddingStore implements EmbeddingStore<TextSegment> {
    private final OliviaDbClient oliviadb;
    private final List<String> ns;

    /** Creates an embedding store persisting vectors and text segments in the given agent-state namespace. */
    public OliviaDbEmbeddingStore(OliviaDbClient oliviadb, List<String> namespace) {
        this.oliviadb = oliviadb;
        this.ns = List.copyOf(namespace);
    }

    @Override
    public String add(Embedding embedding) {
        String id = UUID.randomUUID().toString();
        add(id, embedding, null);
        return id;
    }

    @Override
    public void add(String id, Embedding embedding) {
        add(id, embedding, null);
    }

    @Override
    public String add(Embedding embedding, TextSegment segment) {
        String id = UUID.randomUUID().toString();
        add(id, embedding, segment);
        return id;
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings) {
        List<String> ids = new ArrayList<>();
        for (Embedding e : embeddings) {
            ids.add(add(e));
        }
        return ids;
    }

    @Override
    public void addAll(List<String> ids, List<Embedding> embeddings, List<TextSegment> segments) {
        for (int i = 0; i < ids.size(); i++) {
            add(ids.get(i), embeddings.get(i), segments == null ? null : segments.get(i));
        }
    }

    private void add(String id, Embedding embedding, TextSegment segment) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("embedding", embedding.vector());
        if (segment != null) {
            v.put("text", segment.text());
            Map<String, Object> meta = new LinkedHashMap<>();
            Map<String, String> types = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : segment.metadata().toMap().entrySet()) {
                Object x = e.getValue();
                meta.put(e.getKey(), x instanceof UUID ? x.toString() : x);
                types.put(e.getKey(), x.getClass().getSimpleName());
            }
            v.put("metadata", meta);
            v.put("types", types);
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace", ns);
        args.put("key", id);
        args.put("value", v);
        args.put("vector", embedding.vector());
        args.put("index", List.of("text"));
        oliviadb.statePut(args);
    }

    @Override
    public void remove(String id) {
        // As LangChain4j's EmbeddingStoreWithRemovalIT requires.
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id cannot be null or blank");
        }
        oliviadb.stateDelete(ns, id, false);
    }

    @Override
    public void removeAll(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return; // nothing to remove (EmbeddingStoreWithRemovalIT)
        }
        for (String id : ids) {
            remove(id);
        }
    }

    @Override
    public void removeAll(Filter filter) {
        if (filter == null) {
            throw new IllegalArgumentException("filter cannot be null");
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("filter", toFilter(filter));
        // Every match, in pages of 1000 followed by the server's cursors (spec server-limits.md
        // 9): deleting what is behind a cursor does not move the pages after it.
        for (JsonNode i : oliviadb.stateSearchAll(args)) {
            if (i.path("namespace").size() == ns.size()) {
                remove(i.path("key").asText());
            }
        }
    }

    @Override
    public void removeAll() {
        // Not a prefix delete: that would also remove the stores nested below this one.
        for (JsonNode i : oliviadb.stateListAll(ns, false)) {
            oliviadb.stateDelete(ns, i.path("key").asText(), false);
        }
    }

    @Override
    public EmbeddingSearchResult<TextSegment> search(EmbeddingSearchRequest request) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("vector", request.queryEmbedding().vector());
        args.put("limit", Math.min(1000, Math.max(1, request.maxResults())));
        if (request.filter() != null) {
            args.put("filter", toFilter(request.filter()));
        }
        List<EmbeddingMatch<TextSegment>> out = new ArrayList<>();
        // Pages followed by the server's cursors (1000 a page, spec server-limits.md 9) until
        // maxResults. The prefix also matches stores nested below this one ([a, b] and
        // [a, b, c]): their hits are dropped here, by the length of the namespace.
        int want = request.maxResults();
        int seen = 0;
        for (JsonNode i : oliviadb.stateSearchAll(args)) {
            if (i.path("namespace").size() != ns.size()) {
                continue;
            }
            if (seen++ == want) {
                break;
            }
            double score = RelevanceScore.fromCosineSimilarity(i.path("score").asDouble());
            if (score < request.minScore()) {
                continue;
            }
            JsonNode v = i.path("value");
            float[] vec = new float[v.path("embedding").size()];
            for (int k = 0; k < vec.length; k++) {
                vec[k] = (float) v.path("embedding").get(k).asDouble();
            }
            TextSegment seg = v.has("text") ? TextSegment.from(v.path("text").asText(), metadata(v)) : null;
            out.add(new EmbeddingMatch<>(score, i.path("key").asText(), Embedding.from(vec), seg));
        }
        return new EmbeddingSearchResult<>(out);
    }

    private static Metadata metadata(JsonNode v) {
        Metadata m = new Metadata();
        v.path("metadata").fields().forEachRemaining(e -> {
            JsonNode x = e.getValue();
            switch (v.path("types").path(e.getKey()).asText("String")) {
                case "UUID" -> m.put(e.getKey(), UUID.fromString(x.asText()));
                case "Integer" -> m.put(e.getKey(), x.asInt());
                case "Long" -> m.put(e.getKey(), x.asLong());
                case "Float" -> m.put(e.getKey(), Float.parseFloat(x.asText()));
                case "Double" -> m.put(e.getKey(), x.asDouble());
                default -> m.put(e.getKey(), x.asText());
            }
        });
        return m;
    }

    private static Object val(Object x) {
        return x instanceof UUID ? x.toString() : x;
    }

    /** A LangChain4j metadata filter as an OliviaDB filter. */
    static Map<String, Object> toFilter(Filter f) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (f instanceof And a) {
            m.put("$and", List.of(toFilter(a.left()), toFilter(a.right())));
        } else if (f instanceof Or o) {
            m.put("$or", List.of(toFilter(o.left()), toFilter(o.right())));
        } else if (f instanceof Not n) {
            m.put("$not", toFilter(n.expression()));
        } else if (f instanceof IsEqualTo c) {
            m.put("metadata." + c.key(), Map.of("$eq", val(c.comparisonValue())));
        } else if (f instanceof IsNotEqualTo c) {
            m.put("metadata." + c.key(), Map.of("$ne", val(c.comparisonValue())));
        } else if (f instanceof IsGreaterThan c) {
            m.put("metadata." + c.key(), Map.of("$gt", val(c.comparisonValue())));
        } else if (f instanceof IsGreaterThanOrEqualTo c) {
            m.put("metadata." + c.key(), Map.of("$gte", val(c.comparisonValue())));
        } else if (f instanceof IsLessThan c) {
            m.put("metadata." + c.key(), Map.of("$lt", val(c.comparisonValue())));
        } else if (f instanceof IsLessThanOrEqualTo c) {
            m.put("metadata." + c.key(), Map.of("$lte", val(c.comparisonValue())));
        } else if (f instanceof IsIn c) {
            m.put(
                    "metadata." + c.key(),
                    Map.of(
                            "$in",
                            c.comparisonValues().stream()
                                    .map(OliviaDbEmbeddingStore::val)
                                    .toList()));
        } else if (f instanceof IsNotIn c) {
            m.put(
                    "metadata." + c.key(),
                    Map.of(
                            "$nin",
                            c.comparisonValues().stream()
                                    .map(OliviaDbEmbeddingStore::val)
                                    .toList()));
        } else if (f instanceof ContainsString c) {
            m.put("metadata." + c.key(), Map.of("$contains", c.comparisonValue()));
        } else {
            throw new UnsupportedOperationException("unsupported filter " + f);
        }
        return m;
    }
}
