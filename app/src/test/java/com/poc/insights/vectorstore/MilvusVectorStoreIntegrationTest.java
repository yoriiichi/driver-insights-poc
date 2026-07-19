package com.poc.insights.vectorstore;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.milvus.MilvusContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the real Milvus serving path: collection bootstrap, upsert,
 * filtered ANN search, reconciliation count, superseded-version delete.
 * Excluded from plain `mvn test`; run with `mvn test -Pmilvus-it`.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class MilvusVectorStoreIntegrationTest {

    private static final int DIM = 8;

    @Container
    @SuppressWarnings("resource") // lifecycle owned by the Testcontainers extension
    static final MilvusContainer MILVUS = new MilvusContainer("milvusdb/milvus:v2.6.20")
            // 2.6 images abort on embedded etcd unless standalone mode is explicit
            .withEnv("DEPLOY_MODE", "STANDALONE");

    static MilvusVectorStore store;

    @BeforeAll
    static void initStore() {
        store = new MilvusVectorStore(MILVUS.getEndpoint(), "chunks_it", DIM);
        store.init();
    }

    @Test
    void upsertSearchReconcileAndDelete() {
        UUID moduleId = UUID.randomUUID();
        UUID otherModule = UUID.randomUUID();
        UUID v1 = UUID.randomUUID(), v2 = UUID.randomUUID(), otherV = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        store.upsert(List.of(
                new VectorStore.ChunkVector(target, v2, moduleId, unit(0)),
                new VectorStore.ChunkVector(UUID.randomUUID(), v2, moduleId, unit(1)),
                new VectorStore.ChunkVector(UUID.randomUUID(), v1, moduleId, unit(2)),
                // same direction as 'target' but wrong module: the filter must exclude it
                new VectorStore.ChunkVector(UUID.randomUUID(), otherV, otherModule, unit(0))));

        assertEquals(2, store.countForDocVersion(v2));
        assertEquals(1, store.countForDocVersion(v1));

        List<VectorStore.Scored> hits = store.search(unit(0), moduleId, 10);
        assertEquals(3, hits.size(), "module filter must scope the search");
        assertEquals(target, hits.get(0).chunkId(), "nearest neighbour first");
        assertTrue(hits.get(0).score() > hits.get(1).score());

        store.deleteForDocVersions(List.of(v1));
        assertEquals(0, store.countForDocVersion(v1), "superseded version removed from serving");
        assertEquals(2, store.countForDocVersion(v2));
    }

    /** Unit vector along one axis: cosine similarity is exactly 1 for a match, 0 otherwise. */
    private static float[] unit(int axis) {
        float[] v = new float[DIM];
        v[axis] = 1f;
        return v;
    }
}
