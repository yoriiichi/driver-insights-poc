package com.poc.insights.answer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.gateway.QueryGateway;
import com.poc.insights.retrieval.HybridRetriever;
import com.poc.insights.retrieval.HybridRetriever.Evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Orchestrates: entity detection -> rule lookup -> hybrid retrieval ->
 * (optional) grounded query -> composed answer with citations.
 *
 * Invariant (NFR-3): every number in the answer comes verbatim from either an
 * approved rule card or an executed query result. The composer (mock or LLM)
 * receives evidence only; the LLM path additionally instructs no arithmetic
 * and falls back to the deterministic composer on failure.
 */
@Service
public class AnswerService {

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);

    private final CatalogRepository catalog;
    private final HybridRetriever retriever;
    private final QueryGateway gateway;
    private final LlmClient llm;
    private final ObjectMapper mapper = new ObjectMapper();

    public AnswerService(CatalogRepository catalog, HybridRetriever retriever,
                         QueryGateway gateway, LlmClient llm) {
        this.catalog = catalog;
        this.retriever = retriever;
        this.gateway = gateway;
        this.llm = llm;
    }

    public record Citation(String type, String source, String detail) {}
    public record Answer(String correlationId, String answer, List<Citation> citations,
                         String executedSql, List<Map<String, Object>> rows, boolean degraded) {}

    public Answer answer(String question, String moduleName) {
        String correlationId = UUID.randomUUID().toString();
        UUID moduleId = catalog.moduleIdByName(moduleName);
        log.info("cid={} question=\"{}\" module={}", correlationId, question, moduleName);

        List<Evidence> chunks = retriever.retrieve(question, moduleId, 4);
        List<Map<String, Object>> rules = catalog.approvedRuleCards(moduleId);

        // Deterministic entity detection: which known product does the question mention?
        String entity = detectEntity(question);
        Map<String, Object> matchedRule = rules.isEmpty() ? null : rules.get(0);

        List<Citation> citations = new ArrayList<>();
        for (Evidence e : chunks) {
            citations.add(new Citation("dictionary", e.sourceDoc() + " (v" + e.docVersion() + ")",
                    snippet(e.content())));
        }

        String executedSql = null;
        List<Map<String, Object>> rows = List.of();
        boolean degraded = false;

        if (entity != null && matchedRule != null) {
            try {
                JsonNode rule = mapper.readTree((String) matchedRule.get("canonical_rule"));
                QueryGateway.GroundedResult result = gateway.explainClassification(rule, entity);
                executedSql = result.sql();
                rows = result.rows();
                citations.add(new Citation("rule",
                        matchedRule.get("source_doc") + " (v" + matchedRule.get("doc_version") + ")",
                        (String) matchedRule.get("english_text")));
                citations.add(new Citation("data", "live query (" + rows.size() + " rows)", executedSql));
            } catch (Exception ex) {
                log.warn("cid={} data-layer evidence failed: {}", correlationId, ex.getMessage());
                degraded = true; // semantic-only answer with explicit flag, never a silent guess
            }
        } else if (matchedRule != null) {
            citations.add(new Citation("rule",
                    matchedRule.get("source_doc") + " (v" + matchedRule.get("doc_version") + ")",
                    (String) matchedRule.get("english_text")));
        }

        String composed = llm.compose(question, chunks, matchedRule, rows, degraded);
        try {
            catalog.audit(correlationId, question, moduleId,
                    mapper.writeValueAsString(citations), executedSql, composed);
        } catch (Exception e) {
            log.error("cid={} audit write failed", correlationId, e);
        }
        return new Answer(correlationId, composed, citations, executedSql, rows, degraded);
    }

    private String detectEntity(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        for (String name : gateway.knownProductNames()) {
            if (q.contains(name.toLowerCase(Locale.ROOT))) return name;
        }
        // fall back to partial token match (e.g. "the treadmill" vs "Treadmill")
        for (String name : gateway.knownProductNames()) {
            for (String tok : name.toLowerCase(Locale.ROOT).split("\\s+")) {
                if (tok.length() > 3 && q.contains(tok)) return name;
            }
        }
        return null;
    }

    private static String snippet(String content) {
        return content.length() <= 140 ? content : content.substring(0, 140) + "…";
    }
}
