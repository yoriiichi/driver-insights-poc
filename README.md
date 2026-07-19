# Driver Insights — POC

Proof of concept for the AI-powered driver insights platform: system admins ask
plain-English questions ("why is the Treadmill classified as heavy?") and get
**explain-only** answers that stitch together (a) the driver dictionary,
(b) calculation SQL extracted from Excel, and (c) the rule's version history —
with full provenance and zero LLM-generated numbers. The data layer is never
queried (explain-only decision, 2026-07-19): the only numbers in an answer are
those frozen in approved rule cards.

## What this POC proves

1. **SQL → canonical rules**: sqlglot parses Excel-borne classification SQL
   (CASE logic) into structured rule objects + deterministic English drafts
2. **Versioned ingestion**: manual-trigger, SHA-256 hash change detection —
   unchanged docs skipped; changed docs get a new version, prior approved rule
   cards go `stale`, only that document's artifacts are touched
3. **Dual vector serving behind one SPI**: `VECTORSTORE_MODE=pgvector` (default)
   or `milvus` — same ingestion, same FTS, same fusion; only ANN serving moves.
   Postgres stays system of record in both modes (Milvus holds a serving copy,
   count-reconciled per doc version; an empty Milvus collection is backfilled
   from Postgres at startup, so the flag flips freely both ways)
4. **Hybrid retrieval**: ANN top-k (pgvector HNSW or Milvus AUTOINDEX, cosine)
   + Postgres FTS fused with reciprocal rank fusion; ANN hits are hydrated with
   content + provenance from Postgres. Vector store down ⇒ FTS-only answer with
   an explicit `retrievalDegraded` flag, never a silent partial result
5. **Explain-only lineage answers**: the answer explains the approved rule and
   *how the driver changed* across document versions ("previously (v1) …"),
   with per-version citations; numbers come verbatim from rule cards

## Quickstart

```bash
docker compose up --build        # pgvector mode: db + extractor + app
# open http://localhost:8080  → click "1 · Ingest samples", "2 · Load pending cards",
# approve the weight_class card, then ask: Why is the Treadmill classified as heavy?

# or scripted end-to-end (includes the v2 rule-change walkthrough):
make demo

# Milvus mode — identical behavior, ANN served by Milvus 2.6 standalone:
make run-milvus            # = VECTORSTORE_MODE=milvus docker compose --profile milvus up
```

Expected answer (mock composer, zero API keys needed), after the demo's v2
workbook re-ingestion:

> 'weight_class' is calculated from column(s) weight_kg in datalayer.product_dim:
> when weight_kg > 30 the value is 'heavy'; in all other cases it is 'light'.
> This rule changed in driver_queries.xlsx v2: previously (v1) — … when
> weight_kg > 25 the value is 'heavy' … Business context: …

with citations: dictionary chunks (doc + version), the approved rule card
(doc + version), and `rule-history` entries for prior versions.

**Optional nicer prose:** copy `.env.example` → `.env`, set `APP_LLM_MODE=anthropic`
and `ANTHROPIC_API_KEY`. The LLM only rewrites the evidence draft under a
no-arithmetic instruction and falls back to the deterministic composer on any failure.

## Layout

```
app/           Spring Boot 3 / Java 21 — API, ingestion, catalog, retrieval, vectorstore, UI
extractor/     Python 3.12 + FastAPI + sqlglot — SQL → canonical rules (ingestion path only)
db/init.sql    Catalog schema + pgvector + sample data layer + read-only role
docker/milvus/ Embedded-etcd config for the single-container Milvus standalone service
docs/          Design canon: requirements, action plan, HLD, LLD (migrated from Notion 2026-07-19)
samples/       driver_dictionary.md, driver_queries[.v2].xlsx (regenerate: scripts/make_samples.py)
scripts/       demo.sh (curl walkthrough incl. rule-change demo), make_samples.py
```

## Tests

```bash
make test            # extractor: 5 pytest cases (dialects, alias stripping, fail-soft)
cd app && mvn test   # Java: RRF fusion, hydration order, chunking, hashing,
                     #       explain-only composer, rule matching, reconciliation
make test-milvus     # + Testcontainers-backed Milvus integration test (needs Docker)
```

## Deliberate POC shortcuts (vs. the approved design)

| Cut | Production design |
|---|---|
| Upload-only docs | Confluence REST connector behind the SourceConnector SPI |
| First-approved-rule fallback matching | Verified-rule selection by embedding similarity |
| Mock hashed embeddings | Azure OpenAI text-embedding-3-large (swap point: `EmbeddingService`) |
| No auth | Entra ID OIDC, roles user/reviewer/admin |
| Single flat module | Full Module SPI with Spring auto-discovery + ArchUnit boundary test |
| Single-container Milvus (embedded etcd, local storage) | etcd/MinIO/standalone layout on AKS |
| STRONG consistency on Milvus search/count | BOUNDED consistency + async reconciliation job |
| Plain JSON responses | SSE streaming |

Do **not** ship mock embeddings or the no-auth surface beyond a demo environment.

**Unwired but kept for cheap revert:** `QueryGateway`, the `datalayer` schema,
and the `insights_ro` role remain in the tree but nothing calls them — the
explain-only decision (2026-07-19) removed live-data querying from the answer
path. Re-wiring is a one-line change in `AnswerService`.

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

Response shape for `/chat`: `answer`, `citations[]` (type: dictionary | rule |
rule-history, each with source doc + version), `retrievalDegraded` (true when the
vector store was unavailable and evidence came from keyword search only), and
`correlationId` (joins to the `answer_audit` table). There is no `executedSql`/
`rows` — explain-only answers never touch live data.

## Extractor API (internal, ingestion path only)

```bash
curl -X POST localhost:8000/extract -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT CASE WHEN weight_kg > 25 THEN '\''heavy'\'' ELSE '\''light'\'' END AS weight_class FROM datalayer.product_dim","dialect":"postgres"}'
```
