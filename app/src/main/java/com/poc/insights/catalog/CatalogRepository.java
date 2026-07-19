package com.poc.insights.catalog;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.poc.insights.vectorstore.VectorStore;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Single JDBC-backed repository for the semantic catalog (POC scope).
 * In the full build this splits into per-aggregate repositories.
 */
@Repository
public class CatalogRepository {

    private final JdbcTemplate jdbc;

    public CatalogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID moduleIdByName(String name) {
        return jdbc.queryForObject("SELECT id FROM module WHERE name = ?", UUID.class, name);
    }

    public List<Map<String, Object>> modules() {
        return jdbc.queryForList("SELECT id, name, description FROM module ORDER BY name");
    }

    /** Returns existing document id or creates one. */
    public UUID upsertDocument(UUID moduleId, String sourceType, String name) {
        return jdbc.queryForObject("""
                INSERT INTO source_document (module_id, source_type, name)
                VALUES (?, ?, ?)
                ON CONFLICT (module_id, name)
                DO UPDATE SET source_type = EXCLUDED.source_type
                RETURNING id
                """, UUID.class, moduleId, sourceType, name);
    }

    public Optional<String> latestHash(UUID documentId) {
        List<String> hashes = jdbc.queryForList("""
                SELECT dv.content_hash FROM document_version dv
                JOIN source_document sd ON sd.id = dv.document_id AND sd.current_version = dv.version_no
                WHERE dv.document_id = ?
                """, String.class, documentId);
        return hashes.stream().findFirst();
    }

    /** New version id plus the ids of the versions it supersedes (for vector-store cleanup). */
    public record NewVersion(UUID id, List<UUID> supersededVersionIds) {}

    /** Creates the next document version and marks prior chunks/rule-cards of this doc stale. */
    public NewVersion newVersion(UUID documentId, String contentHash) {
        Integer next = jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) + 1 FROM document_version WHERE document_id = ?",
                Integer.class, documentId);
        List<UUID> superseded = jdbc.queryForList(
                "SELECT id FROM document_version WHERE document_id = ? AND version_no < ?",
                UUID.class, documentId, next);
        UUID versionId = jdbc.queryForObject("""
                INSERT INTO document_version (document_id, version_no, content_hash)
                VALUES (?, ?, ?) RETURNING id
                """, UUID.class, documentId, next, contentHash);
        jdbc.update("UPDATE source_document SET current_version = ? WHERE id = ?", next, documentId);
        // doc changed -> previously approved cards derived from older versions of THIS doc go stale
        jdbc.update("""
                UPDATE rule_card SET review_status = 'stale'
                WHERE review_status = 'approved' AND extracted_query_id IN (
                    SELECT eq.id FROM extracted_query eq
                    JOIN document_version dv ON dv.id = eq.doc_version_id
                    WHERE dv.document_id = ? AND dv.version_no < ?)
                """, documentId, next);
        // old chunks of this doc are removed from retrieval (versions retained for provenance)
        jdbc.update("""
                DELETE FROM chunk WHERE doc_version_id IN (
                    SELECT id FROM document_version WHERE document_id = ? AND version_no < ?)
                """, documentId, next);
        return new NewVersion(versionId, superseded);
    }

    public UUID insertChunk(UUID docVersionId, UUID moduleId, String content, float[] embedding) {
        return jdbc.queryForObject("""
                INSERT INTO chunk (doc_version_id, module_id, content, embedding)
                VALUES (?, ?, ?, ?::vector) RETURNING id
                """, UUID.class, docVersionId, moduleId, content, toVectorLiteral(embedding));
    }

    public UUID insertExtractedQuery(UUID docVersionId, String tab, String sql, String dialect, String status) {
        return jdbc.queryForObject("""
                INSERT INTO extracted_query (doc_version_id, tab_name, raw_sql, dialect, parse_status)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, docVersionId, tab, sql, dialect, status);
    }

    public void insertRuleCard(UUID extractedQueryId, UUID moduleId, String driverKey,
                               String canonicalRuleJson, String englishText) {
        jdbc.update("""
                INSERT INTO rule_card (extracted_query_id, module_id, driver_key, canonical_rule, english_text)
                VALUES (?, ?, ?, ?::jsonb, ?)
                """, extractedQueryId, moduleId, driverKey, canonicalRuleJson, englishText);
    }

    public List<Map<String, Object>> ruleCards(String status) {
        return jdbc.queryForList("""
                SELECT rc.id, m.name AS module, rc.driver_key, rc.english_text,
                       rc.canonical_rule::text AS canonical_rule, rc.review_status,
                       sd.name AS source_doc, dv.version_no AS doc_version
                FROM rule_card rc
                JOIN module m ON m.id = rc.module_id
                JOIN extracted_query eq ON eq.id = rc.extracted_query_id
                JOIN document_version dv ON dv.id = eq.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE rc.review_status = ?
                ORDER BY rc.driver_key
                """, status);
    }

    public int reviewRuleCard(UUID id, String status) {
        return jdbc.update("UPDATE rule_card SET review_status = ? WHERE id = ?", status, id);
    }

    /** Approved rule cards for a module, with full provenance for citations. */
    public List<Map<String, Object>> approvedRuleCards(UUID moduleId) {
        return jdbc.queryForList("""
                SELECT rc.id, rc.driver_key, rc.english_text, rc.canonical_rule::text AS canonical_rule,
                       sd.name AS source_doc, dv.version_no AS doc_version, eq.raw_sql
                FROM rule_card rc
                JOIN extracted_query eq ON eq.id = rc.extracted_query_id
                JOIN document_version dv ON dv.id = eq.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE rc.module_id = ? AND rc.review_status = 'approved'
                """, moduleId);
    }

    /**
     * Full lineage of one driver's rule: the approved card plus its stale
     * predecessors, newest document version first. Powers the "how did this
     * driver change" narrative in explain-only answers.
     */
    public List<Map<String, Object>> ruleCardHistory(UUID moduleId, String driverKey) {
        return jdbc.queryForList("""
                SELECT rc.review_status, rc.driver_key, rc.english_text,
                       rc.canonical_rule::text AS canonical_rule, eq.raw_sql,
                       sd.name AS source_doc, dv.version_no AS doc_version
                FROM rule_card rc
                JOIN extracted_query eq ON eq.id = rc.extracted_query_id
                JOIN document_version dv ON dv.id = eq.doc_version_id
                JOIN source_document sd ON sd.id = dv.document_id
                WHERE rc.module_id = ? AND rc.driver_key = ?
                  AND rc.review_status IN ('approved','stale')
                ORDER BY dv.version_no DESC
                """, moduleId, driverKey);
    }

    /** Every chunk's embedding, for rebuilding an empty vector-store serving copy. */
    public List<VectorStore.ChunkVector> allChunkVectors() {
        return jdbc.query("""
                SELECT id, doc_version_id, module_id, embedding::text AS embedding
                FROM chunk
                """,
                (rs, i) -> new VectorStore.ChunkVector(
                        (UUID) rs.getObject("id"),
                        (UUID) rs.getObject("doc_version_id"),
                        (UUID) rs.getObject("module_id"),
                        parseVectorLiteral(rs.getString("embedding"))));
    }

    public void audit(String correlationId, String question, UUID moduleId,
                      String evidenceJson, String executedSql, String answer) {
        jdbc.update("""
                INSERT INTO answer_audit (correlation_id, question, module_id, evidence, executed_sql, answer)
                VALUES (?, ?, ?, ?::jsonb, ?, ?)
                """, correlationId, question, moduleId, evidenceJson, executedSql, answer);
    }

    public static String toVectorLiteral(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    public static float[] parseVectorLiteral(String literal) {
        String body = literal.substring(1, literal.length() - 1).trim();
        if (body.isEmpty()) return new float[0];
        String[] parts = body.split(",");
        float[] v = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            v[i] = Float.parseFloat(parts[i].trim());
        }
        return v;
    }
}
