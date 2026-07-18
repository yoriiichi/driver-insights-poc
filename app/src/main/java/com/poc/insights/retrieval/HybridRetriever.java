package com.poc.insights.retrieval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.poc.insights.catalog.CatalogRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Hybrid retrieval: pgvector cosine + Postgres full-text search,
 * fused with reciprocal rank fusion. Latest doc versions only
 * (older chunks are deleted on re-ingestion; versions kept for provenance).
 */
@Service
public class HybridRetriever {

    public record Evidence(UUID chunkId, String content, String sourceDoc, int docVersion, double score) {}

    private static final int CANDIDATES = 20;
    private static final int RRF_K = 60;

    private final JdbcTemplate jdbc;
    private final EmbeddingService embeddings;

    public HybridRetriever(JdbcTemplate jdbc, EmbeddingService embeddings) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
    }

    public List<Evidence> retrieve(String question, UUID moduleId, int k) {
        String vec = CatalogRepository.toVectorLiteral(embeddings.embed(question));

        List<Map<String, Object>> byVector = jdbc.queryForList("""
                SELECT c.id, c.content, sd.name AS source_doc, dv.version_no
                FROM chunk c
                JOIN document_version dv ON dv.id = c.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE c.module_id = ?
                ORDER BY c.embedding <=> ?::vector
                LIMIT ?
                """, moduleId, vec, CANDIDATES);

        List<Map<String, Object>> byText = jdbc.queryForList("""
                SELECT c.id, c.content, sd.name AS source_doc, dv.version_no
                FROM chunk c
                JOIN document_version dv ON dv.id = c.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE c.module_id = ? AND c.tsv @@ plainto_tsquery('english', ?)
                ORDER BY ts_rank(c.tsv, plainto_tsquery('english', ?)) DESC
                LIMIT ?
                """, moduleId, question, question, CANDIDATES);

        return fuse(List.of(byVector, byText), k);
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