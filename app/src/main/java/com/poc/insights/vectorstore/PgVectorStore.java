package com.poc.insights.vectorstore;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.poc.insights.catalog.CatalogRepository;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Approach A serving: ANN runs directly on the chunk table's pgvector column.
 * Because Postgres is also the system of record, upsert/delete are no-ops —
 * the catalog write IS the serving write — and reconciliation is trivially
 * consistent (it counts the same rows the catalog just committed).
 */
public class PgVectorStore implements VectorStore {

    private final JdbcTemplate jdbc;

    public PgVectorStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void upsert(List<ChunkVector> chunks) {
        // no-op: chunk.embedding was written by the catalog insert
    }

    @Override
    public List<Scored> search(float[] query, UUID moduleId, int topK) {
        String vec = CatalogRepository.toVectorLiteral(query);
        return jdbc.query("""
                SELECT id, 1 - (embedding <=> ?::vector) AS score
                FROM chunk
                WHERE module_id = ?
                ORDER BY embedding <=> ?::vector
                LIMIT ?
                """,
                (rs, i) -> new Scored((UUID) rs.getObject("id"), rs.getDouble("score")),
                vec, moduleId, vec, topK);
    }

    @Override
    public void deleteForDocVersions(Collection<UUID> docVersionIds) {
        // no-op: the catalog's superseded-chunk DELETE already removed the rows
    }

    @Override
    public long countForDocVersion(UUID docVersionId) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM chunk WHERE doc_version_id = ?", Long.class, docVersionId);
        return n == null ? 0 : n;
    }
}
