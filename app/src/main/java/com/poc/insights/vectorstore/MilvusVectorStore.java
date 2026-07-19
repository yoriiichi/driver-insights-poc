package com.poc.insights.vectorstore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.ConsistencyLevel;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.AddFieldReq;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.UpsertReq;
import io.milvus.v2.service.vector.request.data.FloatVec;
import io.milvus.v2.service.vector.response.QueryResp;
import io.milvus.v2.service.vector.response.SearchResp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Approach B serving: Milvus 2.6 standalone holds a serving copy of every
 * chunk embedding; Postgres remains the system of record and hydrates content
 * and provenance after ANN returns ranked chunk ids.
 *
 * STRONG consistency on search/count keeps the demo deterministic (fresh
 * upserts are immediately visible, no flush choreography) — the production
 * design relaxes this to BOUNDED.
 */
public class MilvusVectorStore implements VectorStore {

    private static final Logger log = LoggerFactory.getLogger(MilvusVectorStore.class);

    private static final int STARTUP_ATTEMPTS = 40;
    private static final long STARTUP_BACKOFF_MS = 3000;

    private final String collection;
    private final int dim;
    private final MilvusClientV2 client;
    private final Gson gson = new Gson();

    public MilvusVectorStore(String uri, String collection, int dim) {
        this.collection = collection;
        this.dim = dim;
        this.client = new MilvusClientV2(ConnectConfig.builder()
                .uri(uri)
                .connectTimeoutMs(10_000)
                .rpcDeadlineMs(30_000)
                .build());
    }

    /**
     * Waits for the server (standalone can take ~1 min on first boot), then
     * creates + loads the collection if absent. Called once by config.
     */
    public void init() {
        boolean exists = withStartupRetry(() ->
                client.hasCollection(HasCollectionReq.builder().collectionName(collection).build()));
        if (!exists) {
            CreateCollectionReq.CollectionSchema schema = client.createSchema();
            schema.addField(AddFieldReq.builder().fieldName("chunk_id")
                    .dataType(DataType.VarChar).maxLength(36).isPrimaryKey(true).autoID(false).build());
            schema.addField(AddFieldReq.builder().fieldName("doc_version_id")
                    .dataType(DataType.VarChar).maxLength(36).build());
            schema.addField(AddFieldReq.builder().fieldName("module_id")
                    .dataType(DataType.VarChar).maxLength(36).build());
            schema.addField(AddFieldReq.builder().fieldName("embedding")
                    .dataType(DataType.FloatVector).dimension(dim).build());
            client.createCollection(CreateCollectionReq.builder()
                    .collectionName(collection)
                    .collectionSchema(schema)
                    .indexParams(List.of(IndexParam.builder()
                            .fieldName("embedding")
                            .indexType(IndexParam.IndexType.AUTOINDEX)
                            .metricType(IndexParam.MetricType.COSINE)
                            .build()))
                    .build());
            log.info("milvus collection '{}' created (dim={})", collection, dim);
        }
        client.loadCollection(LoadCollectionReq.builder().collectionName(collection).build());
    }

    @Override
    public void upsert(List<ChunkVector> chunks) {
        if (chunks.isEmpty()) return;
        List<JsonObject> rows = new ArrayList<>(chunks.size());
        for (ChunkVector c : chunks) {
            JsonObject row = new JsonObject();
            row.addProperty("chunk_id", c.chunkId().toString());
            row.addProperty("doc_version_id", c.docVersionId().toString());
            row.addProperty("module_id", c.moduleId().toString());
            row.add("embedding", gson.toJsonTree(toFloatList(c.embedding())));
            rows.add(row);
        }
        client.upsert(UpsertReq.builder().collectionName(collection).data(rows).build());
    }

    @Override
    public List<Scored> search(float[] query, UUID moduleId, int topK) {
        SearchResp resp = client.search(SearchReq.builder()
                .collectionName(collection)
                .annsField("embedding")
                .data(List.of(new FloatVec(toFloatList(query))))
                .topK(topK)
                .filter("module_id == \"" + moduleId + "\"")
                .consistencyLevel(ConsistencyLevel.STRONG)
                .build());
        List<Scored> out = new ArrayList<>();
        for (SearchResp.SearchResult r : resp.getSearchResults().get(0)) {
            out.add(new Scored(UUID.fromString(String.valueOf(r.getId())), r.getScore()));
        }
        return out;
    }

    @Override
    public void deleteForDocVersions(Collection<UUID> docVersionIds) {
        if (docVersionIds.isEmpty()) return;
        List<String> quoted = docVersionIds.stream().map(id -> "\"" + id + "\"").toList();
        client.delete(DeleteReq.builder()
                .collectionName(collection)
                .filter("doc_version_id in [" + String.join(",", quoted) + "]")
                .build());
    }

    @Override
    public long countForDocVersion(UUID docVersionId) {
        return count("doc_version_id == \"" + docVersionId + "\"");
    }

    /** Total serving-copy size; used by config to decide on a startup backfill. */
    public long totalCount() {
        return count("chunk_id != \"\"");
    }

    private long count(String filter) {
        QueryResp resp = client.query(QueryReq.builder()
                .collectionName(collection)
                .filter(filter)
                .outputFields(List.of("count(*)"))
                .consistencyLevel(ConsistencyLevel.STRONG)
                .build());
        Object n = resp.getQueryResults().get(0).getEntity().get("count(*)");
        return ((Number) n).longValue();
    }

    private <T> T withStartupRetry(java.util.function.Supplier<T> call) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= STARTUP_ATTEMPTS; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                last = e;
                if (attempt % 5 == 0) {
                    log.info("waiting for milvus ({} attempts): {}", attempt, e.getMessage());
                }
                try {
                    Thread.sleep(STARTUP_BACKOFF_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("VECTORSTORE_UNAVAILABLE: interrupted waiting for milvus", ie);
                }
            }
        }
        throw new IllegalStateException("VECTORSTORE_UNAVAILABLE: milvus unreachable after "
                + STARTUP_ATTEMPTS + " attempts", last);
    }

    private static List<Float> toFloatList(float[] v) {
        List<Float> list = new ArrayList<>(v.length);
        for (float x : v) list.add(x);
        return list;
    }
}
