package com.poc.insights;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.poc.insights.answer.AnswerService;
import com.poc.insights.answer.LlmClient;
import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.ingest.IngestionService;
import com.poc.insights.retrieval.HybridRetriever;
import com.poc.insights.vectorstore.VectorStore;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-logic tests (no Spring context, no DB): RRF, hydration order, chunking, hashing, composer, reconciliation. */
class CoreLogicTest {

    @Test
    void rrfPrefersItemsRankedInBothLists() {
        UUID both = UUID.randomUUID(), vecOnly = UUID.randomUUID(), ftsOnly = UUID.randomUUID();
        List<Map<String, Object>> vector = List.of(row(vecOnly, "v"), row(both, "b"));
        List<Map<String, Object>> fts = List.of(row(both, "b"), row(ftsOnly, "f"));

        var fused = HybridRetriever.fuse(List.of(vector, fts), 3);

        assertEquals(both, fused.get(0).chunkId(), "item present in both lists must rank first");
        assertEquals(3, fused.size());
    }

    @Test
    void hydrationPreservesAnnRankAndDropsMissingHits() {
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), gone = UUID.randomUUID();
        var scored = List.of(
                new VectorStore.Scored(first, 0.9),
                new VectorStore.Scored(gone, 0.8),
                new VectorStore.Scored(second, 0.7));
        // hydration returns rows in arbitrary DB order; 'gone' no longer exists in Postgres
        var rows = List.of(row(second, "s"), row(first, "f"));

        var ordered = HybridRetriever.orderByRank(scored, rows);

        assertEquals(2, ordered.size());
        assertEquals(first, ordered.get(0).get("id"));
        assertEquals(second, ordered.get(1).get("id"));
    }

    @Test
    void chunkingSplitsOnMarkdownSections() {
        String doc = "# Title\nintro\n## Heavy Products\nheavy text\n## Light Products\nlight text";
        List<String> chunks = IngestionService.chunkText(doc);
        assertEquals(3, chunks.size());
        assertTrue(chunks.get(1).startsWith("Heavy Products"));
    }

    @Test
    void hashIsStableAndContentSensitive() {
        assertEquals(IngestionService.sha256("abc".getBytes()), IngestionService.sha256("abc".getBytes()));
        assertTrue(!IngestionService.sha256("abc".getBytes()).equals(IngestionService.sha256("abd".getBytes())));
    }

    @Test
    void explainOnlyComposerUsesOnlyRuleCardNumbers() {
        LlmClient llm = new LlmClient("mock", "", "unused");
        var history = List.<Map<String, Object>>of(Map.of(
                "review_status", "approved",
                "english_text", "'weight_class' is calculated from column(s) weight_kg: when weight_kg > 25 the value is 'heavy'.",
                "source_doc", "driver_queries.xlsx", "doc_version", 1));

        String answer = llm.deterministicCompose(List.of(), history, false);

        assertTrue(answer.contains("25"), "threshold must come verbatim from the rule card");
        assertFalse(answer.contains("68"), "no live data values may appear in explain-only answers");
    }

    @Test
    void composerNarratesRuleChangeAcrossVersions() {
        LlmClient llm = new LlmClient("mock", "", "unused");
        var history = List.<Map<String, Object>>of(
                Map.of("review_status", "approved",
                        "english_text", "when weight_kg > 30 the value is 'heavy'.",
                        "source_doc", "driver_queries.xlsx", "doc_version", 2),
                Map.of("review_status", "stale",
                        "english_text", "when weight_kg > 25 the value is 'heavy'.",
                        "source_doc", "driver_queries.xlsx", "doc_version", 1));

        String answer = llm.deterministicCompose(List.of(), history, false);

        assertTrue(answer.contains("30"), "current rule leads the answer");
        assertTrue(answer.contains("changed"), "version change must be narrated");
        assertTrue(answer.contains("previously (v1)"), "prior version cited");
        assertTrue(answer.contains("25"), "prior threshold quoted verbatim");
    }

    @Test
    void composerFlagsDegradedRetrieval() {
        LlmClient llm = new LlmClient("mock", "", "unused");
        String answer = llm.deterministicCompose(List.of(), List.of(), true);
        assertTrue(answer.contains("keyword search only"), "degraded retrieval must be disclosed");
    }

    @Test
    void ruleMatchingPrefersDriverKeyMentionOverFirstCard() {
        var weight = Map.<String, Object>of("driver_key", "weight_class");
        var margin = Map.<String, Object>of("driver_key", "margin_band");

        assertEquals(margin, AnswerService.matchRule("How is the margin band derived?", List.of(weight, margin)));
        assertEquals(weight, AnswerService.matchRule("Why is the Treadmill heavy?", List.of(weight, margin)),
                "no key mentioned -> falls back to first approved card");
    }

    @Test
    void reconciliationMismatchFailsTheRun() {
        IngestionService.verifyReconciled("doc.md", 5, 5);
        var ex = assertThrows(IllegalStateException.class,
                () -> IngestionService.verifyReconciled("doc.md", 5, 4));
        assertTrue(ex.getMessage().startsWith("RECONCILIATION_MISMATCH"));
    }

    @Test
    void vectorLiteralRoundTrips() {
        float[] v = {0.25f, -1.5f, 3f};
        assertArrayEquals(v, CatalogRepository.parseVectorLiteral(CatalogRepository.toVectorLiteral(v)));
    }

    private static Map<String, Object> row(UUID id, String content) {
        return Map.of("id", id, "content", content, "source_doc", "doc", "version_no", 1);
    }
}
