package com.poc.insights;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.poc.insights.answer.LlmClient;
import com.poc.insights.ingest.IngestionService;
import com.poc.insights.retrieval.HybridRetriever;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-logic tests (no Spring context, no DB): RRF, chunking, hashing, composer. */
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
    void deterministicComposerUsesOnlyEvidenceNumbers() {
        LlmClient llm = new LlmClient("mock", "", "unused");
        var rows = List.<Map<String, Object>>of(Map.of(
                "product_name", "Treadmill", "weight_kg", 68.0, "weight_class", "heavy"));
        var rule = Map.<String, Object>of("english_text",
                "'weight_class' is calculated from column(s) weight_kg: when weight_kg > 25 the value is 'heavy'.");
        String answer = llm.deterministicCompose(List.of(), rule, rows, false);
        assertTrue(answer.contains("Treadmill"));
        assertTrue(answer.contains("68.0"), "number must come verbatim from the row");
        assertTrue(answer.contains("heavy"));
    }

    private static Map<String, Object> row(UUID id, String content) {
        return Map.of("id", id, "content", content, "source_doc", "doc", "version_no", 1);
    }
}
