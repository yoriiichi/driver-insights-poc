package com.poc.insights.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.poc.insights.answer.AnswerService;
import com.poc.insights.catalog.CatalogRepository;
import com.poc.insights.ingest.IngestionService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MultipartFile;

/** POC API surface: modules, ingestion, review, chat. Single file by design at this scope. */
@RestController
@RequestMapping("/api/v1")
class ApiControllers {

    private final IngestionService ingestion;
    private final CatalogRepository catalog;
    private final AnswerService answers;

    ApiControllers(IngestionService ingestion, CatalogRepository catalog, AnswerService answers) {
        this.ingestion = ingestion;
        this.catalog = catalog;
        this.answers = answers;
    }

    @GetMapping("/modules")
    List<Map<String, Object>> modules() {
        return catalog.modules();
    }

    /** Upload a text/markdown document (stand-in for the Confluence connector). */
    @PostMapping("/modules/{module}/documents")
    IngestionService.IngestReport uploadDoc(@PathVariable String module,
                                            @RequestParam("file") MultipartFile file) throws Exception {
        require(file);
        return ingestion.ingestTextDocument(module, file.getOriginalFilename(), file.getBytes());
    }

    /** Upload an Excel workbook; only the named tabs are scanned for SQL. */
    @PostMapping("/modules/{module}/excel")
    IngestionService.IngestReport uploadExcel(@PathVariable String module,
                                              @RequestParam("file") MultipartFile file,
                                              @RequestParam("tabs") List<String> tabs) throws Exception {
        require(file);
        if (tabs == null || tabs.isEmpty()) {
            throw new IllegalArgumentException("at least one tab name is required");
        }
        return ingestion.ingestExcel(module, file.getOriginalFilename(), file.getBytes(), tabs);
    }

    @GetMapping("/review/rule-cards")
    List<Map<String, Object>> ruleCards(@RequestParam(defaultValue = "pending") String status) {
        return catalog.ruleCards(status);
    }

    @PostMapping("/review/rule-cards/{id}/{decision}")
    ResponseEntity<Map<String, String>> review(@PathVariable UUID id, @PathVariable String decision) {
        if (!decision.equals("approve") && !decision.equals("reject")) {
            return ResponseEntity.badRequest().body(Map.of("error", "decision must be approve|reject"));
        }
        int n = catalog.reviewRuleCard(id, decision.equals("approve") ? "approved" : "rejected");
        return n == 0 ? ResponseEntity.notFound().build()
                      : ResponseEntity.ok(Map.of("id", id.toString(), "status", decision + "d"));
    }

    public record ChatRequest(String question, String module) {}

    @PostMapping("/chat")
    AnswerService.Answer chat(@RequestBody ChatRequest req) {
        if (req.question() == null || req.question().isBlank()) {
            throw new IllegalArgumentException("question is required");
        }
        return answers.answer(req.question(), req.module() == null ? "drivers" : req.module());
    }

    private static void require(MultipartFile f) {
        if (f == null || f.isEmpty()) throw new IllegalArgumentException("file is required");
    }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> denied(IllegalStateException e) {
        HttpStatus s = e.getMessage() != null && e.getMessage().startsWith("GATEWAY_DENIED")
                ? HttpStatus.FORBIDDEN : HttpStatus.INTERNAL_SERVER_ERROR;
        return ResponseEntity.status(s).body(Map.of("error", e.getMessage()));
    }
}
