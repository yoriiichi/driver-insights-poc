package com.poc.insights.answer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.retrieval.HybridRetriever;
import com.poc.insights.retrieval.HybridRetriever.Evidence;
import com.poc.insights.retrieval.HybridRetriever.Retrieved;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Explain-only orchestration (decision 2026-07-19): rule matching -> hybrid
 * retrieval -> composed lineage explanation with citations. Answers stitch the
 * dictionary, the approved rule, and the rule's version history — the data
 * layer is never queried, so the only numbers allowed are those frozen in
 * approved rule cards.
 *
 * Invariant (NFR-3): every number in the answer comes verbatim from an
 * approved rule card. The composer (mock or LLM) receives evidence only; the
 * LLM path additionally instructs no arithmetic and falls back to the
 * deterministic composer on failure.
 */
@Service
public class AnswerService {

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);

    private final CatalogRepository catalog;
    private final HybridRetriever retriever;
    private final LlmClient llm;
    private final ObjectMapper mapper = new ObjectMapper();

    public AnswerService(CatalogRepository catalog, HybridRetriever retriever, LlmClient llm) {
        this.catalog = catalog;
        this.retriever = retriever;
        this.llm = llm;
    }

    public record Citation(String type, String source, String detail) {}
    public record Answer(String correlationId, String answer, List<Citation> citations,
                         boolean retrievalDegraded) {}

    public Answer answer(String question, String moduleName) {
        String correlationId = UUID.randomUUID().toString();
        UUID moduleId = catalog.moduleIdByName(moduleName);
        log.info("cid={} question=\"{}\" module={}", correlationId, question, moduleName);

        Retrieved retrieved = retriever.retrieve(question, moduleId, 4);
        List<Map<String, Object>> rules = catalog.approvedRuleCards(moduleId);
        Map<String, Object> matchedRule = matchRule(question, rules);

        List<Map<String, Object>> history = matchedRule == null
                ? List.of()
                : catalog.ruleCardHistory(moduleId, (String) matchedRule.get("driver_key"));

        List<Citation> citations = new ArrayList<>();
        for (Evidence e : retrieved.evidence()) {
            citations.add(new Citation("dictionary", e.sourceDoc() + " (v" + e.docVersion() + ")",
                    snippet(e.content())));
        }
        for (Map<String, Object> h : history) {
            String type = "approved".equals(h.get("review_status")) ? "rule" : "rule-history";
            citations.add(new Citation(type,
                    h.get("source_doc") + " (v" + h.get("doc_version") + ")",
                    (String) h.get("english_text")));
        }

        String composed = llm.compose(question, retrieved.evidence(), history, retrieved.vectorDegraded());
        try {
            catalog.audit(correlationId, question, moduleId,
                    mapper.writeValueAsString(citations), null, composed);
        } catch (Exception e) {
            log.error("cid={} audit write failed", correlationId, e);
        }
        return new Answer(correlationId, composed, citations, retrieved.vectorDegraded());
    }

    /**
     * Deterministic rule matching: the driver key (or one of its tokens)
     * mentioned in the question wins; otherwise fall back to the first
     * approved card (POC stand-in for embedding-similarity selection).
     */
    public static Map<String, Object> matchRule(String question, List<Map<String, Object>> rules) {
        if (rules.isEmpty()) return null;
        String q = question.toLowerCase(Locale.ROOT);
        for (Map<String, Object> rule : rules) {
            String key = ((String) rule.get("driver_key")).toLowerCase(Locale.ROOT);
            if (q.contains(key) || q.contains(key.replace('_', ' '))) return rule;
        }
        for (Map<String, Object> rule : rules) {
            for (String tok : ((String) rule.get("driver_key")).toLowerCase(Locale.ROOT).split("_")) {
                if (tok.length() > 3 && q.contains(tok)) return rule;
            }
        }
        return rules.get(0);
    }

    private static String snippet(String content) {
        return content.length() <= 140 ? content : content.substring(0, 140) + "…";
    }
}
