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
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * Spring AI {@link VectorStore} (Spring AI 2.1.0) on OliviaDB agent state: one document per
 * {@link Document} (text, metadata) in one namespace. With an {@link EmbeddingModel} the
 * documents and queries are embedded by it and searched by cosine similarity in OliviaDB;
 * without one OliviaDB ranks by its own text search (BM25 and the server's embedder), whose scores
 * are not similarities: they are scaled against the best hit of the search (1.0 for the best, 0.5
 * for half of it), and {@code similarityThreshold} is evaluated on that scale. Filter
 * expressions are translated to OliviaDB's filter (every operator of Spring AI's filter language:
 * AND, OR, NOT, EQ, NE, GT, GTE, LT, LTE, IN, NIN, ISNULL, ISNOTNULL) on the metadata.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.springai.OliviaDbVectorStore;
 * import java.net.URI;
 * import java.util.List;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     var vectors = new OliviaDbVectorStore(client, List.of("docs"));
 *     System.out.println(vectors.getName());
 * }
 * }
 */
public class OliviaDbVectorStore implements VectorStore {
    private final OliviaDbClient oliviadb;
    private final List<String> ns;
    private final EmbeddingModel embedding;

    /** Creates a vector store that embeds documents and queries with {@code embedding} (or server-side search if {@code null}). */
    public OliviaDbVectorStore(OliviaDbClient oliviadb, List<String> namespace, EmbeddingModel embedding) {
        this.oliviadb = oliviadb;
        this.ns = List.copyOf(namespace);
        this.embedding = embedding;
    }

    /** Creates a vector store using OliviaDB's server-side text and embedding search without a client {@link EmbeddingModel}. */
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
            put(d, embedding != null ? embedding.embed(d) : null);
        }
    }

    /**
     * Writes documents with the embeddings the caller computed (Spring AI 2.1 {@code upsert}): a
     * document with an id that exists replaces it, text, metadata and vector. Every vector of the
     * batch must have one length, and the length of the store's {@link EmbeddingModel} when it
     * has one; a batch that does not is refused before anything is written. Without a model the
     * server holds whatever lengths it is given: the first vector written is not checked.
     */
    @Override
    public void upsert(List<EmbeddedDocument> documents) {
        int width = embedding != null ? embedding.dimensions() : -1;
        for (EmbeddedDocument e : documents) {
            int n = e.embedding().length;
            if (width < 0) {
                width = n;
            }
            if (n != width) {
                throw new IllegalArgumentException("embedding of length " + n + " for document "
                        + e.document().getId() + ": expected " + width);
            }
        }
        for (EmbeddedDocument e : documents) {
            put(e.document(), e.embedding());
        }
    }

    private void put(Document d, float[] vector) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("text", d.getText());
        v.put("metadata", d.getMetadata());
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace", ns);
        args.put("key", d.getId());
        args.put("value", v);
        args.put("index", List.of("text"));
        if (vector != null) {
            args.put("vector", vector);
        }
        oliviadb.statePut(args);
    }

    @Override
    public void delete(List<String> ids) {
        for (String id : ids) {
            oliviadb.stateDelete(ns, id, false);
        }
    }

    @Override
    public void delete(Filter.Expression filter) {
        // Pages of 1000 (the server's largest) followed by its cursors: a cursor holds the
        // position reached, so deleting what is behind it does not move the pages after it.
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("filter", toFilter(filter));
        for (JsonNode i : oliviadb.stateSearchAll(args)) {
            if (i.path("namespace").size() == ns.size()) {
                oliviadb.stateDelete(ns, i.path("key").asText(), false);
            }
        }
    }

    /**
     * Searches by an embedding the caller computed (the request's query text is not used): the
     * documents nearest by cosine similarity, filtered and cut by the request. With an
     * {@link EmbeddingModel} the query must have its length ({@link IllegalArgumentException}
     * otherwise); without one the length is not checked.
     */
    @Override
    public List<Document> similaritySearch(float[] queryEmbedding, SearchRequest request) {
        if (embedding != null && queryEmbedding.length != embedding.dimensions()) {
            throw new IllegalArgumentException(
                    "query embedding of length " + queryEmbedding.length + ": expected " + embedding.dimensions());
        }
        return search(queryEmbedding, request);
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        return search(embedding != null ? embedding.embed(request.getQuery()) : null, request);
    }

    private List<Document> search(float[] vector, SearchRequest request) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("namespace_prefix", ns);
        args.put("limit", Math.min(1000, Math.max(1, request.getTopK())));
        if (vector != null) {
            args.put("vector", vector);
        } else {
            args.put("query", request.getQuery());
        }
        if (request.hasFilterExpression()) {
            args.put("filter", toFilter(request.getFilterExpression()));
        }
        List<Document> out = new ArrayList<>();
        List<JsonNode> hits = topHits(args, request.getTopK());
        // Cosine similarities (with an EmbeddingModel) are on the scale of the threshold. The
        // server's own ranking is a rank fusion with scores near 0.03 at best: there the
        // threshold is read against the best hit of this search (1.0 is the best, 0.5 half of it).
        double best = 0;
        for (JsonNode i : hits) {
            best = Math.max(best, i.path("score").asDouble(0));
        }
        for (JsonNode i : hits) {
            double score = i.path("score").asDouble(0);
            double compared = vector != null ? score : best > 0 ? score / best : 0;
            if (compared < request.getSimilarityThreshold()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = OliviaDbClientJson.toMap(i.path("value").path("metadata"));
            out.add(Document.builder()
                    .id(i.path("key").asText())
                    .text(i.path("value").path("text").asText())
                    .metadata(meta)
                    .score(compared)
                    .build());
        }
        return out;
    }

    /**
     * The first {@code k} hits of this store: pages followed by the server's cursors (1000 a page,
     * spec server-limits.md 9) until {@code k}. {@code namespace_prefix} also matches the stores
     * nested below this one (a store {@code [a, b]} and a store {@code [a, b, c]}): their hits
     * are dropped here, by the length of the namespace, and the next ones are read.
     */
    private List<JsonNode> topHits(Map<String, Object> args, int k) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode i : oliviadb.stateSearchAll(args)) {
            if (out.size() == k) {
                break;
            }
            if (i.path("namespace").size() == ns.size()) {
                out.add(i);
            }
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
