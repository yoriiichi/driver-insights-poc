package com.poc.insights.retrieval;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.poc.insights.vectorstore.VectorStore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Hybrid retrieval: ANN via the VectorStore SPI (pgvector or Milvus) + Postgres
 * full-text search, fused with reciprocal rank fusion. ANN returns ranked chunk
 * ids only; content and provenance are hydrated from Postgres (system of record).
 * Latest doc versions only (older chunks are deleted on re-ingestion; versions
 * kept for provenance).
 *
 * Vector store down => FTS-only answer with an explicit degraded flag
 * (VECTORSTORE_UNAVAILABLE), never a silent partial result.
 */
@Service
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    public record Evidence(UUID chunkId, String content, String sourceDoc, int docVersion, double score) {}

    public record Retrieved(List<Evidence> evidence, boolean vectorDegraded) {}

    private static final int CANDIDATES = 20;
    private static final int RRF_K = 60;

    private final JdbcTemplate jdbc;
    private final EmbeddingService embeddings;
    private final VectorStore vectorStore;

    public HybridRetriever(JdbcTemplate jdbc, EmbeddingService embeddings, VectorStore vectorStore) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.vectorStore = vectorStore;
    }

    public Retrieved retrieve(String question, UUID moduleId, int k) {
        boolean vectorDegraded = false;
        List<Map<String, Object>> byVector = List.of();
        try {
            List<VectorStore.Scored> scored =
                    vectorStore.search(embeddings.embed(question), moduleId, CANDIDATES);
            byVector = hydrate(scored);
        } catch (Exception e) {
            log.warn("VECTORSTORE_UNAVAILABLE: {} — falling back to FTS-only retrieval", e.getMessage());
            vectorDegraded = true;
        }

        List<Map<String, Object>> byText = jdbc.queryForList("""
                SELECT c.id, c.content, sd.name AS source_doc, dv.version_no
                FROM chunk c
                JOIN document_version dv ON dv.id = c.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE c.module_id = ? AND c.tsv @@ plainto_tsquery('english', ?)
                ORDER BY ts_rank(c.tsv, plainto_tsquery('english', ?)) DESC
                LIMIT ?
                """, moduleId, question, question, CANDIDATES);

        return new Retrieved(fuse(List.of(byVector, byText), k), vectorDegraded);
    }

    /** Content + provenance for ANN hits, from Postgres, in ANN rank order. */
    private List<Map<String, Object>> hydrate(List<VectorStore.Scored> scored) {
        if (scored.isEmpty()) return List.of();
        String placeholders = String.join(",", Collections.nCopies(scored.size(), "?"));
        Object[] ids = scored.stream().map(VectorStore.Scored::chunkId).toArray();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id, c.content, sd.name AS source_doc, dv.version_no
                FROM chunk c
                JOIN document_version dv ON dv.id = c.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE c.id IN (%s)
                """.formatted(placeholders), ids);
        return orderByRank(scored, rows);
    }

    /** Reorders hydrated rows to ANN rank; hits missing from Postgres are dropped. */
    public static List<Map<String, Object>> orderByRank(List<VectorStore.Scored> scored,
                                                        List<Map<String, Object>> rows) {
        Map<UUID, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            byId.put((UUID) row.get("id"), row);
        }
        List<Map<String, Object>> out = new ArrayList<>(scored.size());
        for (VectorStore.Scored s : scored) {
            Map<String, Object> row = byId.get(s.chunkId());
            if (row != null) out.add(row);
        }
        return out;
    }

    /** Reciprocal rank fusion: score(d) = sum over lists of 1 / (RRF_K + rank). */
    public static List<Evidence> fuse(List<List<Map<String, Object>>> rankedLists, int k) {
        Map<UUID, Double> scores = new HashMap<>();
        Map<UUID, Map<String, Object>> rows = new HashMap<>();
        for (List<Map<String, Object>> list : rankedLists) {
            for (int rank = 0; rank < list.size(); rank++) {
                Map<String, Object> row = list.get(rank);
                UUID id = (UUID) row.get("id");
                scores.merge(id, 1.0 / (RRF_K + rank + 1), Double::sum);
                rows.putIfAbsent(id, row);
            }
        }
        List<Evidence> out = new ArrayList<>();
        scores.entrySet().stream()
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(k)
                .forEach(e -> {
                    Map<String, Object> r = rows.get(e.getKey());
                    out.add(new Evidence(e.getKey(), (String) r.get("content"),
                            (String) r.get("source_doc"),
                            ((Number) r.get("version_no")).intValue(), e.getValue()));
                });
        return out;
    }
}
