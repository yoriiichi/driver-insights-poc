package com.poc.insights.ingest;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.retrieval.EmbeddingService;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Manual-trigger ingestion with hash-based change detection.
 *
 * Text docs -> versioned + chunked + embedded.
 * Excel docs -> only manifest-selected tabs read; each SQL row goes to the
 * extraction sidecar; resulting rule cards land in the review queue (pending).
 */
@Service
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

    private final CatalogRepository catalog;
    private final EmbeddingService embeddings;
    private final RestClient extractor;
    private final ObjectMapper mapper = new ObjectMapper();

    public IngestionService(CatalogRepository catalog, EmbeddingService embeddings, RestClient extractorClient) {
        this.catalog = catalog;
        this.embeddings = embeddings;
        this.extractor = extractorClient;
    }

    public record IngestReport(String document, String action, int version, int chunks, int ruleCards) {}

    public IngestReport ingestTextDocument(String moduleName, String docName, byte[] content) {
        UUID moduleId = catalog.moduleIdByName(moduleName);
        UUID docId = catalog.upsertDocument(moduleId, "upload", docName);
        String hash = sha256(content);

        if (catalog.latestHash(docId).map(hash::equals).orElse(false)) {
            log.info("doc={} unchanged (hash match), skipping", docName);
            return new IngestReport(docName, "skipped_unchanged", -1, 0, 0);
        }
        UUID versionId = catalog.newVersion(docId, hash);
        List<String> chunks = chunkText(new String(content));
        for (String c : chunks) {
            catalog.insertChunk(versionId, moduleId, c, embeddings.embed(c));
        }
        log.info("doc={} ingested, chunks={}", docName, chunks.size());
        return new IngestReport(docName, "ingested", currentVersion(chunks), chunks.size(), 0);
    }

    public IngestReport ingestExcel(String moduleName, String docName, byte[] content, List<String> tabs)
            throws Exception {
        UUID moduleId = catalog.moduleIdByName(moduleName);
        UUID docId = catalog.upsertDocument(moduleId, "excel", docName);
        String hash = sha256(content);

        if (catalog.latestHash(docId).map(hash::equals).orElse(false)) {
            return new IngestReport(docName, "skipped_unchanged", -1, 0, 0);
        }
        UUID versionId = catalog.newVersion(docId, hash);

        int cards = 0;
        try (InputStream in = new java.io.ByteArrayInputStream(content);
             XSSFWorkbook wb = new XSSFWorkbook(in)) {
            for (String tabName : tabs) {
                Sheet sheet = wb.getSheet(tabName);
                if (sheet == null) {
                    log.warn("tab '{}' not found in {}, skipping", tabName, docName);
                    continue;
                }
                cards += ingestSqlTab(sheet, versionId, moduleId, tabName);
            }
        }
        return new IngestReport(docName, "ingested", 0, 0, cards);
    }

    /** Expects header row: query_name | dialect | sql */
    private int ingestSqlTab(Sheet sheet, UUID versionId, UUID moduleId, String tabName) {
        int cards = 0;
        boolean header = true;
        for (Row row : sheet) {
            if (header) { header = false; continue; }
            String dialect = cell(row, 1, "postgres");
            String sql = cell(row, 2, null);
            if (sql == null || sql.isBlank()) continue;

            JsonNode result = extractor.post().uri("/extract")
                    .body(Map.of("sql", sql, "dialect", dialect))
                    .retrieve().body(JsonNode.class);

            String status = result.path("parse_status").asText("failed");
            UUID eqId = catalog.insertExtractedQuery(versionId, tabName, sql, dialect, status);

            for (JsonNode rule : result.path("rules")) {
                catalog.insertRuleCard(eqId, moduleId,
                        rule.path("driver_key").asText(),
                        rule.toString(),
                        rule.path("english_draft").asText());
                cards++;
            }
        }
        log.info("tab={} extracted ruleCards={}", tabName, cards);
        return cards;
    }

    public static List<String> chunkText(String text) {
        // POC chunking: split on markdown h2 sections, fall back to ~600-char windows
        List<String> out = new ArrayList<>();
        for (String section : text.split("(?m)^## ")) {
            String s = section.strip();
            if (s.isEmpty()) continue;
            if (s.length() <= 800) {
                out.add(s);
            } else {
                for (int i = 0; i < s.length(); i += 600) {
                    out.add(s.substring(i, Math.min(s.length(), i + 600)));
                }
            }
        }
        return out;
    }

    private static String cell(Row row, int idx, String dflt) {
        if (row.getCell(idx) == null) return dflt;
        String v = row.getCell(idx).getStringCellValue();
        return v == null || v.isBlank() ? dflt : v.trim();
    }

    private static int currentVersion(List<?> ignored) {
        return 0; // report enrichment is out of POC scope; version visible via API
    }

    public static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}