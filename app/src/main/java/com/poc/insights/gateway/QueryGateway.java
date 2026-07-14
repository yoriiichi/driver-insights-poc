package com.poc.insights.gateway;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Governed, read-only access to the data layer.
 *
 * Defence in depth (all three active even in the POC):
 *  1. Connects as a least-privilege DB role (SELECT on datalayer schema only)
 *  2. Statement-type check: SELECT/WITH only
 *  3. Query timeout (30s) and row cap (500) set on the JdbcTemplate
 *
 * The grounded SQL is BUILT FROM THE APPROVED CANONICAL RULE — never free-form
 * and never LLM-generated. This is the POC stand-in for the verified-query library.
 */
@Service
public class QueryGateway {

    private static final Pattern READ_ONLY = Pattern.compile("^\\s*(SELECT|WITH)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_.]*$");

    private final JdbcTemplate dataLayer;

    public QueryGateway(@Qualifier("dataLayerJdbc") JdbcTemplate dataLayer) {
        this.dataLayer = dataLayer;
    }

    public record GroundedResult(String sql, List<Map<String, Object>> rows) {}

    /**
     * Builds and executes the evidence query for a case_mapping rule:
     * the classifying column, the CASE expression exactly as extracted, filtered
     * to the entity the user asked about.
     */
    public GroundedResult explainClassification(JsonNode rule, String entityFilter) {
        String table = requireSafe(rule.path("source_tables").path(0).asText());
        String column = requireSafe(rule.path("input_columns").path(0).asText());
        String driverKey = requireSafe(rule.path("driver_key").asText());

        StringBuilder caseExpr = new StringBuilder("CASE");
        for (JsonNode b : rule.path("branches")) {
            String when = b.path("when").asText();
            String then = b.path("then").asText().replace("'", "''");
            if ("otherwise".equals(when)) {
                caseExpr.append(" ELSE '").append(then).append("'");
            } else {
                caseExpr.append(" WHEN ").append(sanitizeCondition(when)).append(" THEN '").append(then).append("'");
            }
        }
        caseExpr.append(" END");

        String sql = "SELECT product_name, " + column + ", " + caseExpr + " AS " + driverKey
                + " FROM " + table
                + " WHERE lower(product_name) LIKE lower(?)";

        if (!READ_ONLY.matcher(sql).find()) {
            throw new IllegalStateException("GATEWAY_DENIED: non-read statement");
        }
        List<Map<String, Object>> rows = dataLayer.queryForList(sql, "%" + entityFilter + "%");
        return new GroundedResult(sql, rows);
    }

    /** Names of entities in the data layer, used for deterministic entity detection in questions. */
    public List<String> knownProductNames() {
        return dataLayer.queryForList("SELECT product_name FROM datalayer.product_dim", String.class);
    }

    private static String requireSafe(String ident) {
        if (ident == null || !SAFE_IDENT.matcher(ident).matches()) {
            throw new IllegalStateException("GATEWAY_DENIED: unsafe identifier '" + ident + "'");
        }
        return ident;
    }

    /** Conditions come from the parsed AST of a REVIEWED rule card; still: no statement chaining. */
    private static String sanitizeCondition(String cond) {
        if (cond.contains(";") || cond.toLowerCase().contains("--")) {
            throw new IllegalStateException("GATEWAY_DENIED: unsafe condition");
        }
        return cond;
    }
}
