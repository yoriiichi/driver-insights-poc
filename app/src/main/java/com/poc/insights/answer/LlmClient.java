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
 * Answer composer.
 *
 * mock mode (default, zero keys): deterministic template assembly — the answer is
 * literally stitched from rule text + query rows, which is the strongest possible
 * demonstration of "no hallucinated numbers".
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

    public String compose(String question, List<Evidence> chunks, Map<String, Object> rule,
                          List<Map<String, Object>> rows, boolean degraded) {
        String deterministic = deterministicCompose(chunks, rule, rows, degraded);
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

    public String deterministicCompose(List<Evidence> chunks, Map<String, Object> rule,
                                       List<Map<String, Object>> rows, boolean degraded) {
        StringBuilder sb = new StringBuilder();
        if (!rows.isEmpty()) {
            Map<String, Object> r = rows.get(0);
            Object name = r.get("product_name");
            String classification = null;
            Object measure = null;
            String measureCol = null;
            for (Map.Entry<String, Object> e : r.entrySet()) {
                if (e.getKey().equals("product_name")) continue;
                if (e.getValue() instanceof Number) { measure = e.getValue(); measureCol = e.getKey(); }
                else classification = String.valueOf(e.getValue());
            }
            sb.append(name).append(" is classified as '").append(classification).append("'")
                    .append(" because its ").append(humanize(measureCol)).append(" is ").append(measure).append(". ");
            if (rule != null) {
                sb.append("The rule: ").append(rule.get("english_text")).append(" ");
            }
        } else if (rule != null) {
            sb.append(rule.get("english_text")).append(" ");
        }
        if (chunks != null && !chunks.isEmpty()) {
            sb.append("Business context: ").append(snippetOf(chunks.get(0).content()));
        }
        if (degraded) {
            sb.append(" [Note: live data was unavailable; this answer uses the approved rule and dictionary only.]");
        }
        return sb.toString().trim();
    }

    private String anthropicCompose(String question, String evidenceAnswer) throws Exception {
        String system = "You rewrite the provided evidence-based answer into clear plain English for a "
                + "non-technical audience. STRICT RULES: use ONLY facts and numbers present in the draft; "
                + "never compute, estimate, or add numbers; never mention SQL or table names; keep it under "
                + "120 words. If you cannot comply, return the draft unchanged.";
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

    private static String humanize(String col) {
        return col == null ? "value" : col.replace('_', ' ');
    }

    private static String snippetOf(String s) {
        return s.length() <= 220 ? s : s.substring(0, 220) + "…";
    }
}