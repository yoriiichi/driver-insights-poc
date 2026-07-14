# Driver Insights — POC

Proof of concept for the AI-powered driver insights platform: system admins ask
plain-English questions ("why is the Treadmill classified as heavy?") and get
answers grounded in (a) the driver dictionary, (b) calculation SQL extracted from
Excel, and (c) live data — with full provenance and zero LLM-generated numbers.

## What this POC proves

1. **SQL → canonical rules**: sqlglot parses Excel-borne classification SQL
   (CASE logic) into structured rule objects + deterministic English drafts
2. **Versioned ingestion**: manual-trigger, SHA-256 hash change detection —
   unchanged docs skipped; changed docs get a new version, prior approved rule
   cards go `stale`, only that document's artifacts are touched
3. **Hybrid retrieval**: pgvector (HNSW/cosine) + Postgres FTS fused with
   reciprocal rank fusion
4. **Grounded answers**: evidence SQL is built from the *approved* canonical
   rule (never free-form, never LLM-written), executed through a read-only
   gateway (least-privilege role + SELECT-only check + 30s timeout + 500-row cap);
   every number in the answer is copied verbatim from rule or rows

## Quickstart

```bash
docker compose up --build        # db (pgvector) + extractor + app
# open http://localhost:8080  → click "1 · Ingest samples", "2 · Load pending cards",
# approve the weight_class card, then ask: Why is the Treadmill classified as heavy?

# or scripted end-to-end:
make demo
```

Expected answer (mock composer, zero API keys needed):

> Treadmill is classified as 'heavy' because its weight kg is 68.00. The rule:
> 'weight_class' is calculated from column(s) weight_kg in datalayer.product_dim:
> when weight_kg > 25 the value is 'heavy'; in all other cases it is 'light'. …

with citations: dictionary chunk (doc + version), rule card (doc + version), and
the executed SQL + rows.

**Optional nicer prose:** copy `.env.example` → `.env`, set `APP_LLM_MODE=anthropic`
and `ANTHROPIC_API_KEY`. The LLM only rewrites the evidence draft under a
no-arithmetic instruction and falls back to the deterministic composer on any failure.

## Layout

```
app/         Spring Boot 3 / Java 21 — API, ingestion, catalog, retrieval, gateway, UI
extractor/   Python 3.12 + FastAPI + sqlglot — SQL → canonical rules (ingestion path only)
db/init.sql  Catalog schema + pgvector + sample data layer + read-only role
samples/     driver_dictionary.md, driver_queries.xlsx (regenerate: scripts/make_samples.py)
scripts/     demo.sh (curl walkthrough), make_samples.py
```

## Tests

```bash
make test            # extractor: 5 pytest cases (dialects, alias stripping, fail-soft)
cd app && mvn test   # Java: RRF fusion, chunking, hashing, grounded composer
```

## Deliberate POC shortcuts (vs. the approved design)

| Cut | Production design |
|---|---|
| Upload-only docs | Confluence REST connector behind the SourceConnector SPI |
| Same-Postgres `datalayer` schema | SQL Server / Hive Thrift via JDBC per source |
| First-approved-rule matching | Verified-query library selected by embedding similarity |
| Mock hashed embeddings | Azure OpenAI text-embedding-3-large (swap point: `EmbeddingService`) |
| No auth | Entra ID OIDC, roles user/reviewer/admin |
| Single flat module | Full Module SPI with Spring auto-discovery + ArchUnit boundary test |
| Plain JSON responses | SSE streaming |

Do **not** ship mock embeddings or the no-auth surface beyond a demo environment.

## API usage

Base URL: `http://localhost:8080/api/v1`

```bash
# List modules
curl :8080/api/v1/modules

# Ingest a dictionary/text document (re-run with same content → skipped_unchanged)
curl -F "file=@samples/driver_dictionary.md" \
  localhost:8080/api/v1/modules/drivers/documents

# Ingest an Excel workbook — ONLY the named tabs are scanned for SQL
curl -F "file=@samples/driver_queries.xlsx" -F "tabs=Driver Queries" \
  localhost:8080/api/v1/modules/drivers/excel

# Review queue
curl "localhost:8080/api/v1/review/rule-cards?status=pending"
curl -X POST localhost:8080/api/v1/review/rule-cards/{id}/approve   # or /reject

# Ask a question (answers only use approved rule cards)
curl -X POST localhost:8080/api/v1/chat -H 'Content-Type: application/json' \
  -d '{"question":"Why is the Treadmill classified as heavy?","module":"drivers"}'
```

Response shape for `/chat`: `answer`, `citations[]` (type: dictionary | rule | data,
each with source doc + version), `executedSql`, `rows`, `degraded` (true when live
data was unavailable and the answer fell back to rule + dictionary only), and
`correlationId` (joins to the `answer_audit` table).

## Extractor API (internal, ingestion path only)

```bash
curl -X POST localhost:8000/extract -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT CASE WHEN weight_kg > 25 THEN '\''heavy'\'' ELSE '\''light'\'' END AS weight_class FROM datalayer.product_dim","dialect":"postgres"}'
```
