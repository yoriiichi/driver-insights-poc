package com.poc.insights.vectorstore;

import java.util.List;

import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.retrieval.EmbeddingService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Serving-mode switch: VECTORSTORE_MODE=pgvector (default) | milvus.
 * Everything downstream depends only on the VectorStore interface, so the
 * flag is the single point of difference between the two POC modes.
 */
@Configuration
public class VectorStoreConfig {

    private static final Logger log = LoggerFactory.getLogger(VectorStoreConfig.class);

    @Bean
    @ConditionalOnProperty(name = "app.vectorstore.mode", havingValue = "pgvector", matchIfMissing = true)
    public VectorStore pgVectorStore(JdbcTemplate jdbc) {
        log.info("vectorstore mode: pgvector");
        return new PgVectorStore(jdbc);
    }

    @Bean
    @ConditionalOnProperty(name = "app.vectorstore.mode", havingValue = "milvus")
    public VectorStore milvusVectorStore(
            @Value("${app.milvus.uri}") String uri,
            @Value("${app.milvus.collection}") String collection,
            CatalogRepository catalog) {
        log.info("vectorstore mode: milvus uri={} collection={}", uri, collection);
        MilvusVectorStore store = new MilvusVectorStore(uri, collection, EmbeddingService.DIM);
        store.init();
        // Backfill: flipping the flag on an already-ingested catalog must "just work".
        // Postgres is the system of record, so an empty collection is rebuilt from it.
        if (store.totalCount() == 0) {
            List<VectorStore.ChunkVector> all = catalog.allChunkVectors();
            if (!all.isEmpty()) {
                store.upsert(all);
                log.info("milvus backfill from postgres: {} chunks", all.size());
            }
        }
        return store;
    }
}
