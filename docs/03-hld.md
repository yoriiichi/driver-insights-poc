# 03 · HLD & Tech Stack

## Architecture overview

Two deployables on AKS in one namespace: the **Spring Boot app** (API, orchestrator,
catalog, retrieval, gateway, ingestion coordination) and the **Python extraction
sidecar** (sqlglot parsing + rule drafting; ingestion-path only, never in the query
path). One **PostgreSQL 16 + pgvector** instance holds the relational catalog,
embeddings, doc versions, job table, and audit log. The React SPA talks REST/SSE to the
app.

```mermaid
flowchart TB
    subgraph Clients
        UI[React SPA - chat, provenance, review, admin]
    end
    subgraph AKS[AKS namespace]
        APP[Spring Boot app - orchestrator, retrieval, gateway, ingestion]
        EXT[Python sidecar - sqlglot extractor]
    end
    subgraph Data[Data & AI]
        PG[(PostgreSQL 16 + pgvector - catalog, vectors, audit, jobs)]
        LLM[Azure-hosted LLM + embeddings]
        DL[(SQL Server / Postgres / Hadoop via JDBC)]
        CONF[Confluence REST API]
    end
    UI -->|REST + SSE| APP
    APP -->|HTTP - ingestion only| EXT
    APP -->|SQL + vector search| PG
    APP -->|chat + embeddings| LLM
    APP -->|read-only JDBC, timeouts, row caps| DL
    APP -->|fetch pages| CONF
    EXT -->|LLM explain call| LLM
```

## Answer flow (explain-only — decision 2026-07-19)

1. Question arrives → correlation ID assigned, audit row opened
2. Intent + module routing (LLM classification against module descriptors)
3. Hybrid retrieval: ANN via VectorStore SPI (pgvector or Milvus) + tsvector BM25-style
   FTS → reciprocal rank fusion → rule cards + chunks (latest doc versions only)
4. Rule lineage assembled: the approved rule card plus its stale predecessors for the
   matched driver (version history from the catalog)
5. Answer composed by LLM from retrieved chunks + rule cards + version lineage
   **only** — numbers are copied verbatim from approved rule cards, never computed;
   live data is never queried
6. Response streamed via SSE with citations: dictionary chunks, approved rule,
   rule-history entries — each with doc + version

## Ingestion flow (manual trigger)

1. `POST /modules/{id}/ingest` (whole manifest or single source/document)
2. Fetch/receive content → SHA-256 hash → unchanged docs skipped entirely
3. Changed docs → new `document_version` → chunk + embed; SQL found in Excel tabs →
   sidecar → canonical rules + English draft → review queue
4. Schema harvester refreshes DDL snapshots so extraction is schema-aware
5. Run report: changed / skipped / failed

## Tech stack

| Layer | Choice | Rationale |
|---|---|---|
| App runtime | Java 21 + Spring Boot 3.x | Org standard; virtual threads for slow LLM/JDBC calls |
| AI orchestration | Spring AI | GA, enterprise-mainstream, provider-agnostic |
| LLM | Azure OpenAI GPT-5.x or Claude via Azure AI Foundry | In-tenancy; swappable behind Spring AI |
| Embeddings | Azure OpenAI text-embedding-3-large | Same procurement path |
| Store | PostgreSQL 16 + pgvector (Azure Flexible Server) | Catalog + vectors + audit in one system; HNSW/cosine |
| Retrieval | pgvector + tsvector FTS + reciprocal rank fusion | Hybrid without extra infra |
| Extraction | Python 3.12 + FastAPI + sqlglot | Only credible dialect-aware parser (Hive/Spark/T-SQL/Postgres) + lineage |
| Excel | Apache POI (in app) | Enterprise standard; named-tab reads |
| Data access | JDBC + HikariCP; HiveServer2/Spark Thrift for Hadoop | Zero new infra; read-only accounts |
| Confluence | Atlassian REST API (MCP adapter optional later) | Zero-approval path |
| API | REST + OpenAPI; SSE streaming | Boring and tool-friendly |
| AuthN/Z | Entra ID OIDC via Spring Security; roles user/reviewer/admin | SSO day one |
| Jobs | Postgres job table + Spring async executors | Manual-trigger workload; no broker |
| Cache | Caffeine in-process | <10 concurrent users |
| Frontend | React + TypeScript | Standard |
| Deploy | Docker on AKS | Org platform |
| Observability | Micrometer → Prometheus/Grafana; JSON logs → Splunk; OTel traces | Existing stack |
| Secrets | Azure Key Vault (CSI) | Standard |
| Migrations | Flyway | Versioned schema |
| Evals | RAGAS golden-set CI gate (runs in sidecar runtime) | Most-adopted OSS RAG eval |

**Deliberate exclusions:** Kafka (job table gives retry/status/history in SQL),
Elasticsearch (pgvector + FTS covers corpus size), Trino (existing Thrift/JDBC
endpoints suffice; optional later).

## Vector store & orchestration — two approaches (added 2026-07-18)

**Decision record:** Approach B (Milvus + agent orchestration) selected by Yash,
2026-07-18, on stated expectation of high vector scale. Approach A retained as
documented fallback: if production corpus lands **< ~5M vectors**, Approach A is the
recommended reversion (Milvus becomes pure ops cost below that threshold). Revisit
checkpoint: measure actual embedding count at end of M1 ingestion.

**Explain-only pivot APPROVED (Yash, 2026-07-19):** the query gateway /
verified-query execution is removed from the answer path. Answers are lineage
explanations stitched from approved rule cards, dictionary chunks, and the rule's
version history, with citation provenance (`rule` / `rule-history` / `dictionary`);
the only numbers permitted in an answer are those frozen in approved rule cards — live
data is never queried. Gateway code and the read-only data-layer account remain in the
repo, unwired, for cheap revert. Query-gateway rows in the tables below are superseded
by this decision. Both vector-serving approaches are implemented in the POC behind a
`VectorStore` SPI switched by `VECTORSTORE_MODE=pgvector|milvus` (verified 2026-07-19:
identical answers in both modes; Milvus-down degrades to FTS-only with an explicit
flag; empty Milvus collection backfills from Postgres at startup).

### Approach A — pgvector single-store (baseline)

Everything lives in PostgreSQL 16. No new infrastructure. Single-pass answer pipeline.

| Layer | Purpose in HLD | Purpose in LLD |
|---|---|---|
| API layer (Spring Boot REST/SSE) | Single entry point for chat, ingestion, review, catalog | ChatController streams tokens + citations; correlation ID opens audit row |
| Orchestrator (single-pass) | Route question → retrieve → optionally execute → compose | IntentRouter (LLM classify over module descriptors) → HybridRetriever → EvidenceFetcher → AnswerComposer → CitationBuilder; fixed linear pipeline |
| Retrieval layer | Hybrid semantic + lexical recall over catalog | pgvector HNSW cosine top-40 + tsvector FTS top-40 → RRF in a single SQL query; latest doc versions only |
| Catalog / provenance store (PostgreSQL) | System of record: rules, chunks, vectors, doc versions, audit | All tables from LLD data model incl. embedding vector(3072) on chunk + verified_query; transactional consistency between citation and vector is free |
| Query gateway *(superseded for answer path)* | Only path to live data; zero hallucinated numbers | Read-only tx, 30 s timeout, 500-row cap, schema allow-list from SchemaBinding |
| Extraction sidecar (Python/sqlglot) | Ingestion-time SQL → canonical rules + lineage | POST /extract, /lineage; never in query path |
| Ingestion layer | Manifest-driven, manual, hash-gated versioning | SHA-256 skip, document_version lineage, rule cards go stale on change |

**Strengths:** one store = one consistency domain; RRF is a SQL query; deterministic
pipeline is directly RAGAS-gateable; minimal ops. **Limits:** single-node Postgres
vector ceiling (~tens of millions of vectors with tuning/pgvectorscale); HNSW params
immutable post-creation; no horizontal vector scale-out.

### Approach B — Milvus vector serving + agent orchestration (selected)

PostgreSQL stays **system of record** (catalog, FTS, lineage, doc versions, rule
cards, audit). Milvus 2.6 becomes the **vector serving layer**. Answer pipeline
becomes a bounded 5-stage agent DAG.

| Layer | Purpose in HLD | Purpose in LLD |
|---|---|---|
| API layer | Unchanged | Unchanged; agent trace ID added to audit row |
| Agent orchestrator (5-stage DAG) | Decompose question → parallel evidence gathering → bounded collaboration → grounded synthesis → verification | Explicit state machine in core (no agent framework): Planner (2–5 typed sub-questions) → Retrieval workers (parallel, emit immutable Evidence objects: artifact_id, doc_version, chunk_ref, sql_fragment_ref, lineage_path — never prose) → Gap-check (max 1 extra round, hard cap) → Synthesizer (composes only from evidence pool, claim→evidence tagging) → Verifier (NLI faithfulness pass; unsupported claims stripped or one regenerate, then fail loud). Planner + Verifier at temperature 0; per-request token/call budget; full trace persisted |
| Vector serving (Milvus 2.6) | ANN search at scale; horizontal scale-out path | Standalone deployment on AKS first (Woodpecker WAL, no Pulsar/Kafka dep); scalar fields chunk_id, doc_version_id, module, artifact_type; queries always filter doc_version_id IN (active) — staleness excluded by predicate, hard-deleted by cleanup job |
| Retrieval layer | Hybrid recall spanning two stores | Milvus ANN top-k + Postgres FTS top-k → RRF moves into Java app layer → hydrate citations from Postgres by chunk_id. Milvus down ⇒ degrade to FTS-only + response banner (Milvus down ≠ system down) |
| Catalog / provenance store (PostgreSQL) | System of record; provenance anchor unchanged | Drops vector serving duty; keeps embedding column optional for fallback; all provenance joins stay in-store |
| Ingestion layer | Dual-store write with reconciliation | Write Postgres first → upsert Milvus; batch-only writes make consistency an ingest-time problem; post-ingest reconciliation step (count/checksum per doc_version across stores) fails the manifest run on mismatch |
| Query gateway / sidecar *(gateway superseded for answer path)* | Unchanged | Unchanged |
| Evals | Two-layer gate | RAGAS on final answers (faithfulness/citation precision) + new golden set for sub-question decomposition quality. Kill-switch: if Verifier rejects >10–15% on golden set, drop to decomposition-only single pass (stages 1, 2, 4) |

**Strengths:** horizontal vector scale (Milvus handles tens of millions to billions of
vectors), decomposition improves recall on multi-hop questions, evidence-ID-only agent
handoffs preserve the zero-hallucination invariant. **Costs:** second stateful system
on AKS (ops, monitoring, backups), dual-store consistency machinery, RRF leaves SQL,
higher latency and LLM spend per answer (5–10 calls vs 1–2), eval surface doubles.

### Comparison summary

| Dimension | A: pgvector | B: Milvus + agents |
|---|---|---|
| Vector scale ceiling | ~tens of millions (tuned) | Billions, horizontal |
| Consistency model | Single transactional domain | Dual-store + ingest-time reconciliation |
| Answer latency | Seconds (1–2 LLM calls) | Tens of seconds (5–10 LLM calls) |
| Determinism / eval-ability | High — fixed pipeline | Bounded — capped DAG, full traces, temp-0 planner/verifier |
| Ops footprint | Postgres only | + Milvus standalone (→ distributed if forced by benchmark) |
| Multi-hop question quality | Baseline (optional 2nd retrieval round) | Better via decomposition + gap-check |
