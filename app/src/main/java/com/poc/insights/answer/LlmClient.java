package com.poc.insights.answer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poc.insights.retrieval.HybridRetriever.Evidence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Explain-only answer composer: stitches the approved rule, its version
 * history, and dictionary context into a lineage explanation. No live data is
 * ever queried — the only numbers available are those frozen in rule cards.
 *
 * mock mode (default, zero keys): deterministic template assembly — the answer
 * is literally stitched from rule + history text, which is the strongest
 * possible demonstration of "no hallucinated numbers".
 *
 * anthropic mode (APP_LLM_MODE=anthropic + ANTHROPIC_API_KEY): the LLM rewrites the
 * SAME evidence into friendlier prose under a no-arithmetic instruction; any failure
 * falls back to the deterministic composer.
 */
@Service
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private final String mode;
    private final String apiKey;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public LlmClient(@Value("${app.llm.mode:mock}") String mode,
                     @Value("${app.llm.api-key:}") String apiKey,
                     @Value("${app.llm.model:claude-sonnet-4-6}") String model) {
        this.mode = mode;
        this.apiKey = apiKey;
        this.model = model;
    }

    /**
     * @param ruleHistory approved card first, then stale predecessors
     *                    (CatalogRepository.ruleCardHistory order)
     */
    public String compose(String question, List<Evidence> chunks,
                          List<Map<String, Object>> ruleHistory, boolean retrievalDegraded) {
        String deterministic = deterministicCompose(chunks, ruleHistory, retrievalDegraded);
        if (!"anthropic".equalsIgnoreCase(mode) || apiKey.isBlank()) {
            return deterministic;
        }
        try {
            return anthropicCompose(question, deterministic);
        } catch (Exception e) {
            log.warn("LLM compose failed, using deterministic answer: {}", e.getMessage());
            return deterministic;
        }
    }

    public String deterministicCompose(List<Evidence> chunks,
                                       List<Map<String, Object>> ruleHistory, boolean retrievalDegraded) {
        StringBuilder sb = new StringBuilder();
        Map<String, Object> current = ruleHistory == null || ruleHistory.isEmpty()
                ? null : ruleHistory.get(0);
        if (current != null) {
            sb.append(current.get("english_text")).append(" ");
            Map<String, Object> prior = priorVersion(ruleHistory);
            if (prior != null) {
                sb.append("This rule changed in ").append(current.get("source_doc"))
                        .append(" v").append(current.get("doc_version"))
                        .append(": previously (v").append(prior.get("doc_version")).append(") — ")
                        .append(prior.get("english_text")).append(" ");
            }
        } else {
            sb.append("No approved calculation rule matches this question yet. ");
        }
        if (chunks != null && !chunks.isEmpty()) {
            sb.append("Business context: ").append(snippetOf(chunks.get(0).content()));
        }
        if (retrievalDegraded) {
            sb.append(" [Note: semantic search was unavailable; evidence came from keyword search only.]");
        }
        return sb.toString().trim();
    }

    /** Newest stale predecessor whose text actually differs from the approved rule. */
    private static Map<String, Object> priorVersion(List<Map<String, Object>> history) {
        Object currentText = history.get(0).get("english_text");
        for (int i = 1; i < history.size(); i++) {
            if (!currentText.equals(history.get(i).get("english_text"))) {
                return history.get(i);
            }
        }
        return null;
    }

    private String anthropicCompose(String question, String evidenceAnswer) throws Exception {
        String system = "You rewrite the provided evidence into a clear plain-English explanation of how "
                + "a business driver is calculated and how it changed across document versions. STRICT "
                + "RULES: use ONLY facts and numbers present in the draft; never compute, estimate, or "
                + "add numbers; never claim to know current data values — this system does not query "
                + "live data; never mention SQL or table names; keep it under 150 words. If you cannot "
                + "comply, return the draft unchanged.";
        String body = mapper.writeValueAsString(Map.of(
                "model", model,
                "max_tokens", 400,
                "system", system,
                "messages", List.of(Map.of("role", "user",
                        "content", "Question: " + question + "\n\nEvidence-based draft:\n" + evidenceAnswer))));
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.anthropic.com/v1/messages"))
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .header("content-type", "application/json")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("LLM_UNAVAILABLE: http " + resp.statusCode());
        }
        return mapper.readTree(resp.body()).path("content").path(0).path("text").asText(evidenceAnswer);
    }

    private static String snippetOf(String s) {
        return s.length() <= 220 ? s : s.substring(0, 220) + "…";
    }
}