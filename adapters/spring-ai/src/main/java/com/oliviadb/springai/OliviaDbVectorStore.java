// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * Spring AI {@link VectorStore} (Spring AI 2.1.0) on OliviaDB agent state: one document per
 * {@link Document} (text, metadata) in one namespace. With an {@link EmbeddingModel} the
 * documents and queries are embedded by it and searched by cosine similarity in OliviaDB;
 * without one OliviaDB ranks by its own text search (BM25 and the server's embedder). Filter
 * expressions are translated to OliviaDB's filter (every operator of Spring AI's filter language:
 * AND, OR, NOT, EQ, NE, GT, GTE, LT, LTE, IN, NIN, ISNULL, ISNOTNULL) on the metadata.
 */
public class OliviaDbVectorStore implements VectorStore {
    private final OliviaDbClient oliviadb;
    private final List<String> ns;
    private final EmbeddingModel embedding;

    public OliviaDbVectorStore(OliviaDbClient oliviadb, List<String> namespace, EmbeddingModel embedding) {
        this.oliviadb = oliviadb;
        this.ns = List.copyOf(namespace);
        this.embedding = embedding;
    }

    public OliviaDbVectorStore(OliviaDbClient oliviadb, List<String> namespace) {
        this(oliviadb, namespace, null);
    }

    @Override
    public String getName() {
        return "OliviaDbVectorStore";
    }

    @Override
    public void add(List<Document> documents) {
        for (Document d : documents) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("text", d.getText());
            v.put("metadata", d.getMetadata());
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("namespace", ns);
            args.put("key", d.getId());
            args.put("value", v);
            args.put("index", List.of("text"));
            if (embedding != null) {
                args.put("vector", embedding.embed(d));
            }
            oliviadb.statePut(args);
        }
    }

    @Override
    public void delete(List<String> ids) {
        for (String id : ids) {
            oliviadb.stateDelete(ns, id, false);
        }
    }

    @Override
    public void delete(Filter.Expression filter) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("filter", toFilter(filter));
        args.put("limit", 100000);
        for (JsonNode i : oliviadb.stateSearch(args)) {
            if (i.path("namespace").size() == ns.size()) {
                oliviadb.stateDelete(ns, i.path("key").asText(), false);
            }
        }
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("limit", request.getTopK());
        if (embedding != null) {
            args.put("vector", embedding.embed(request.getQuery()));
        } else {
            args.put("query", request.getQuery());
        }
        if (request.hasFilterExpression()) {
            args.put("filter", toFilter(request.getFilterExpression()));
        }
        List<Document> out = new ArrayList<>();
        for (JsonNode i : oliviadb.stateSearch(args)) {
            double score = i.path("score").asDouble(0);
            if (score < request.getSimilarityThreshold()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = OliviaDbClientJson.toMap(i.path("value").path("metadata"));
            out.add(Document.builder()
                    .id(i.path("key").asText())
                    .text(i.path("value").path("text").asText())
                    .metadata(meta)
                    .score(score)
                    .build());
        }
        return out;
    }

    /** A Spring AI filter expression as an OliviaDB filter over the documents' metadata. */
    static Map<String, Object> toFilter(Filter.Operand op) {
        if (op instanceof Filter.Group g) {
            return toFilter(g.content());
        }
        if (!(op instanceof Filter.Expression e)) {
            throw new IllegalArgumentException("not a filter expression: " + op);
        }
        Map<String, Object> f = new LinkedHashMap<>();
        switch (e.type()) {
            case AND -> f.put("$and", List.of(toFilter(e.left()), toFilter(e.right())));
            case OR -> f.put("$or", List.of(toFilter(e.left()), toFilter(e.right())));
            case NOT -> f.put("$not", toFilter(e.left()));
            case ISNULL -> f.put(field(e), Map.of("$exists", false));
            case ISNOTNULL -> f.put(field(e), Map.of("$exists", true));
            default -> {
                String o = switch (e.type()) {
                    case EQ -> "$eq";
                    case NE -> "$ne";
                    case GT -> "$gt";
                    case GTE -> "$gte";
                    case LT -> "$lt";
                    case LTE -> "$lte";
                    case IN -> "$in";
                    case NIN -> "$nin";
                    default -> throw new IllegalArgumentException("filter operator " + e.type());
                };
                f.put(field(e), Map.of(o, ((Filter.Value) e.right()).value()));
            }
        }
        return f;
    }

    private static String field(Filter.Expression e) {
        return "metadata." + ((Filter.Key) e.left()).key().replace("\"", "").replace("'", "");
    }
}
