package com.poc.insights.vectorstore;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Vector serving SPI. Postgres is the system of record in every mode — chunks
 * and their embeddings always land in the catalog first; an implementation of
 * this interface only owns the ANN serving copy.
 *
 * Ingestion contract (Approach B): Postgres commits first -> upsert here ->
 * countForDocVersion reconciliation; a mismatch fails the ingestion run.
 */
public interface VectorStore {

    /** Sync the serving copy for freshly ingested chunks. */
    void upsert(List<ChunkVector> chunks);

    /** Ranked ANN search over one module's chunks; higher score = more similar. */
    List<Scored> search(float[] query, UUID moduleId, int topK);

    /** Remove serving copies belonging to superseded document versions. */
    void deleteForDocVersions(Collection<UUID> docVersionIds);

    /** Reconciliation check: serving-side chunk count for one document version. */
    long countForDocVersion(UUID docVersionId);

    record ChunkVector(UUID chunkId, UUID docVersionId, UUID moduleId, float[] embedding) {}

    record Scored(UUID chunkId, double score) {}
}
