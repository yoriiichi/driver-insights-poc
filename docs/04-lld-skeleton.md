# 04 · LLD Skeleton

> **Update 2026-07-19 — explain-only pivot approved (Yash).** The query gateway /
> verified-query execution is removed from the answer path. Superseded below:
> `IntentRouter` kind `DATA_GROUNDED`, `EvidenceFetcher`, `QueryGateway.execute`, and
> verified-query selection in the answer flow. Answers are now lineage explanations
> composed from approved rule cards, dictionary chunks, and the rule's version history
> (approved card + `stale` predecessors per driver), with citations typed
> `dictionary | rule | rule-history`; the only numbers permitted are those frozen in
> approved rule cards, and `/chat` responses carry `retrievalDegraded` instead of
> `executedSql`/`rows`. Gateway code and `GATEWAY_*` errors stay in the tree, unwired,
> for cheap revert. See [03 · HLD](03-hld.md) decision record.

## Implementation status (POC, 2026-07-19)

What of this skeleton exists in the repo today (`app/`, single flat module):

- **Implemented:** `vectorstore/` SPI (`VectorStore`, `PgVectorStore`,
  `MilvusVectorStore` — Milvus 2.6.20 standalone, Java SDK 2.6.22) with
  `VECTORSTORE_MODE=pgvector|milvus`; Postgres-first ingest + count reconciliation
  (`RECONCILIATION_MISMATCH` fails the run); startup backfill of an empty Milvus
  collection from Postgres; Milvus-down ⇒ FTS-only + `VECTORSTORE_UNAVAILABLE`
  degradation with `retrievalDegraded` on `/chat`; explain-only composition with
  `ruleCardHistory` version lineage; hash-gated versioned ingestion; review queue;
  `answer_audit`. Tests: RRF/hydration/composer/reconciliation units +
  Testcontainers-Milvus integration test (`-Pmilvus-it`; `docker-java.properties`
  pins `api.version=1.44` for Docker Engine 29).
- **POC simplifications vs. this page:** deterministic driver-key matching instead of
  LLM `IntentRouter`; no `verified_query`/`synonym`/`routing_failure`/`golden_qa`/
  `ingestion_run`/`schema_snapshot` tables yet; plain JSON instead of SSE; no auth;
  mock embeddings (768-d instead of 3072-d); single flat module, no Module SPI
  auto-discovery yet.
- **Not started:** 5-stage agent pipeline (`orchestrator/` rework below), Confluence
  connector, schema harvester, Entra OIDC, `evidence`/`agent_trace` tables.

## Repository tree (target)

```text
driver-insights/
├─ app/                                  # Spring Boot 3.x, Java 21
│  └─ src/main/java/com/company/insights/
│     ├─ core/
│     │  ├─ spi/                          # THE module contract
│     │  │  ├─ ModuleDescriptor.java      # id, name, description for LLM router, synonyms seed
│     │  │  ├─ SourceConnector.java       # fetch(manifestEntry) -> RawDocument
│     │  │  ├─ LogicExtractor.java        # extract(sql, schemaCtx) -> RuleDraft (default impl calls sidecar)
│     │  │  ├─ QueryTemplateProvider.java # module's verified queries (YAML-backed default)
│     │  │  └─ SchemaBinding.java         # tables/schemas the module owns (allow-list source)
│     │  ├─ ingestion/                    # ManifestService, IngestionRunService, HashService, VersioningService, ExcelTabReader (POI), ConfluenceClient, SchemaHarvester
│     │  ├─ catalog/                      # JPA entities + repositories for all tables below
│     │  ├─ retrieval/                    # HybridRetriever, RankFusion (RRF), EmbeddingService
│     │  ├─ vectorstore/                  # VectorStore SPI (see Approach B deltas)
│     │  ├─ orchestrator/                 # IntentRouter, EvidenceFetcher, AnswerComposer, CitationBuilder
│     │  ├─ gateway/                      # QueryGateway, ConnectionRegistry, Guardrails (unwired since 2026-07-19)
│     │  ├─ review/                       # RuleCardReviewService, RoutingFailureService
│     │  ├─ api/                          # ChatController (SSE), ModuleController, IngestController, DocumentController, ReviewController, CatalogController
│     │  ├─ security/                     # Entra OIDC config, role guards
│     │  └─ config/
│     └─ modules/
│        └─ drivers/                      # DriversModuleDescriptor, manifest.yaml, driver-queries.yaml (custom impls only if defaults insufficient)
│  └─ src/test/java/...                   # incl. ArchUnit rule: modules -> core only, core never -> modules
├─ extractor/                             # Python 3.12 + FastAPI sidecar
│  ├─ main.py                             # POST /extract, POST /lineage, GET /health
│  ├─ parse.py                            # sqlglot AST -> canonical rules (schema-aware)
│  ├─ explain.py                          # LLM English draft of rule
│  ├─ lineage.py                          # column-level lineage graph
│  └─ tests/ + corpus/                    # golden SQL corpus per dialect
├─ ui/                                    # React + TS: chat, provenance panel, review console, admin
├─ db/migrations/                         # Flyway V1__catalog.sql ...
├─ evals/                                 # golden_qa set + RAGAS runner (CI gate)
├─ docker/  Makefile  docker-compose.yml
```

## Data model (key tables)

- `module` (id PK, name, descriptor_json, status)
- `source_document` (id PK, module_id FK, source_type enum[confluence|upload|excel|schema], external_ref, current_version_id)
- `document_version` (id PK, document_id FK, version_no, content_hash UNIQUE per doc, raw_content ref, ingested_at, ingestion_run_id FK)
- `ingestion_run` (id PK, module_id, trigger_user, scope, status, report_json, started/finished)
- `extracted_query` (id PK, doc_version_id FK, tab_name, raw_sql, dialect, parse_status)
- `rule_card` (id PK, extracted_query_id FK, driver_key, canonical_rule_json, english_text, review_status enum[pending|approved|rejected|stale], reviewed_by, superseded_by FK nullable)
- `chunk` (id PK, doc_version_id FK, module_id, text, embedding vector(3072) HNSW-cosine, tsv tsvector GIN)
- `verified_query` (id PK, module_id, nl_text, sql_template, params_json, target_source, embedding vector, origin enum[excel|golden_pair], status)
- `schema_snapshot` (id PK, module_id, source, table_name, ddl_json, harvested_at)
- `synonym` (id PK, module_id, driver_key, term)
- `routing_failure` (id PK, question, module_guess, created_at, resolution)
- `golden_qa` (id PK, module_id, question, expected_answer, expected_sources_json)
- `answer_audit` (id PK, correlation_id, user, question, module_id, retrieved_ids_json, executed_query_ids_json, answer_text, latency_ms, created_at)

Indexes: HNSW on both embedding columns; GIN on chunk.tsv; btree on
(module_id, review_status), (document_id, version_no), answer_audit.correlation_id.

## API surface (REST, /api/v1)

- `POST /modules` — register module + manifest → 201
- `PUT /modules/{id}/manifest` — update sources/tabs → 200
- `POST /modules/{id}/ingest?source=&documentId=` — trigger run → 202 {runId}
- `GET /modules/{id}/ingestions/{runId}` — status + report → 200
- `POST /modules/{id}/documents` — multipart upload (docs/Excel; `tabs[]` override) → 202
- `POST /chat` — {question, moduleId?} → SSE stream: tokens + final citations block
- `GET /answers/{correlationId}/provenance` → 200 full evidence tree
- `GET /review/rule-cards?status=pending` · `POST /review/rule-cards/{id}/approve|reject` (role: reviewer)
- `GET /review/routing-failures` · `POST /review/routing-failures/{id}/resolve` (creates synonym or golden pair)
- `GET /catalog/modules/{id}/drivers` · `GET /catalog/drivers/{key}/rules`
- Status codes: 400 validation, 401/403 auth, 404, 409 (duplicate ingest in flight),
  422 (unparsable SQL — lands in review as parse_failed), 503 (LLM down)

## Core contracts

- `IntentRouter.route(question) -> RoutedIntent{moduleId, kind: SEMANTIC|OUT_OF_SCOPE}` —
  LLM classify over module descriptors; OUT_OF_SCOPE logs routing_failure
  *(kind `DATA_GROUNDED` superseded 2026-07-19)*
- `HybridRetriever.retrieve(q, moduleId, k) -> List<Evidence>` — RRF(vector top-40,
  FTS top-40) → top-k, latest doc versions only
- ~~`EvidenceFetcher.fetch(intent, ruleCards) -> QueryEvidence`~~ — *superseded
  2026-07-19; replaced by rule lineage assembly (`ruleCardHistory`: approved card +
  stale predecessors per driver)*
- ~~`QueryGateway.execute(VerifiedQuery, params) -> ResultSetSnapshot`~~ — *superseded
  for the answer path; code kept unwired (read-only tx, 30 s timeout, 500-row cap,
  schema allow-list from SchemaBinding)*
- `AnswerComposer.compose(question, evidence) -> StreamedAnswer` — prompt forbids
  arithmetic; numbers must appear verbatim in approved rule cards; citation builder
  maps each claim to evidence IDs
- Sidecar: `POST /extract {sql, dialect, schemas[]} -> {canonical_rules[],
  english_draft, lineage, warnings[]}`

## Error handling

- Taxonomy: `INGEST_FETCH_FAILED`, `INGEST_PARSE_FAILED`, `EXTRACTOR_UNAVAILABLE`,
  `RETRIEVAL_EMPTY`, `GATEWAY_TIMEOUT`*, `GATEWAY_DENIED`* , `LLM_UNAVAILABLE`,
  `ANSWER_UNGROUNDED` (composer self-check fail → retry once → refuse), plus
  Approach B: `VECTORSTORE_UNAVAILABLE`, `RECONCILIATION_MISMATCH`,
  `VERIFIER_REJECTED`, `AGENT_BUDGET_EXCEEDED`
  — *`GATEWAY_*` retained only by the unwired gateway code*
- Retries: exponential backoff + jitter on Confluence, LLM, sidecar calls (3 attempts)
- Circuit breakers (Resilience4j): LLM endpoint, sidecar
- Idempotency: ingestion idempotent by content hash; one in-flight run per module
  (409); chat non-idempotent by design, audit-logged

## Resilience & scaling

- Vector store down → degraded mode: FTS-only retrieval, explicit `retrievalDegraded`
  flag *(replaces the pre-pivot "data layer down" degraded mode)*
- LLM down → 503 with retry-after; no fallback model silently swapped
- SSE heartbeats every 15 s; graceful shutdown drains in-flight answers (virtual
  threads + Spring lifecycle)
- Horizontal scale point: app is stateless (Caffeine cache is warm-up only) → replicas
  behind ingress; Postgres + Milvus are the stateful ceiling, fine at this load

## Test plan

- Unit: RankFusion, HashService, VersioningService, CitationBuilder, composer lineage
  narrative, reconciliation gate
- Integration: Testcontainers (Postgres+pgvector, Milvus), WireMock (Confluence, LLM),
  full ingest→retrieve→answer path
- Extractor: golden SQL corpus per dialect (Hive, Spark, T-SQL, Postgres) with expected
  canonical rules
- ArchUnit: module dependency direction
- Evals: RAGAS on golden_qa (faithfulness ≥ 0.85, answer correctness ≥ 0.8 gate) in CI
  from M2
- Load: k6 smoke at 20 concurrent chats

## Config & secrets

- Env: `DB_URL`, `LLM_ENDPOINT`, `LLM_DEPLOYMENT`, `EMBED_DEPLOYMENT`,
  `CONFLUENCE_BASE_URL`, `EXTRACTOR_URL`, `DATA_SOURCES_JSON` (per-source JDBC +
  allow-list; unwired-gateway only), `OIDC_*`, `MILVUS_URI`, `MILVUS_COLLECTION`,
  `VECTORSTORE_MODE` (pgvector|milvus), `AGENT_MAX_LLM_CALLS`, `AGENT_TOKEN_BUDGET`
- Secrets via Key Vault CSI: DB creds, LLM key, Confluence token, data-layer service
  accounts
- `.env.example` in repo; per-module manifests in `modules/*/manifest.yaml`

## Approach A vs Approach B deltas (added 2026-07-18)

See [03 · HLD](03-hld.md) § "Vector store & orchestration — two approaches" for the
decision record (Approach B selected; A is fallback below ~5M vectors).

**Approach A (pgvector):** the tree, data model, contracts, and error taxonomy above
are exact — no changes.

**Approach B (Milvus + agents)** — structural deltas only; everything not listed is
unchanged. *The `vectorstore/` block below is implemented in the POC (2026-07-19); the
`orchestrator/` rework is not started.*

Repository tree additions:

```text
app/src/main/java/com/company/insights/core/
├─ vectorstore/                     # IMPLEMENTED in POC: VectorStore SPI
│  ├─ VectorStore.java              # upsert(chunks), search(embedding, moduleId, k), deleteForDocVersions(ids), countForDocVersion(id)
│  ├─ PgVectorStore.java            # Approach A impl / degraded-mode fallback
│  └─ MilvusVectorStore.java        # milvus-sdk-java 2.6.x; scalar-field filters; startup backfill
├─ orchestrator/                    # NOT STARTED: 5-stage agent state machine
│  ├─ AgentPipeline.java            # plan → retrieve → gapCheck → synthesize → verify
│  ├─ Planner.java                  # question → 2–5 typed SubQuestions (temp 0)
│  ├─ RetrievalWorker.java          # parallel per sub-question; emits Evidence only
│  ├─ GapChecker.java               # coverage check; max 1 extra round (hard cap)
│  ├─ Synthesizer.java              # evidence-pool-only composition; claim→evidence map
│  ├─ Verifier.java                 # NLI faithfulness; strip/regenerate-once/fail-loud
│  └─ AgentTrace.java               # full per-answer trace, persisted
```

Data model additions:

- `evidence` (id PK, correlation_id, sub_question_id, artifact_type
  enum[chunk|rule_card|lineage|schema], artifact_id, doc_version_id FK, created_at) —
  immutable; agents exchange evidence IDs, never prose
- `agent_trace` (id PK, correlation_id, stage, llm_calls, tokens, decisions_json,
  started/finished)
- `answer_audit` + columns: sub_questions_json, evidence_ids_json, verifier_verdict,
  rejected_claims_json
- `chunk.embedding` becomes nullable (fallback only) — *POC keeps it NOT NULL:
  Postgres stays system of record and feeds the startup backfill*; Milvus collection:
  vector + scalars chunk_id, doc_version_id, module_id; AUTOINDEX/cosine

Contract changes:

- `HybridRetriever` — RRF moves from SQL into Java: fuse(VectorStore.search top-40,
  Postgres FTS top-40) → hydrate citations from Postgres by chunk_id *(implemented)*
- Ingestion — write Postgres first, then VectorStore.upsert; ReconciliationStep
  (count per doc_version across stores) fails the run on mismatch *(implemented;
  checksum variant deferred)*
- Staleness — superseded-version vectors deleted from Milvus on re-ingestion
  *(implemented)*; production adds predicate filtering doc_version_id IN (active) +
  cleanup job so correctness never depends on deletion alone
- Budgets — per-request LLM call/token budget enforced in AgentPipeline; Planner ≤ 2
  rounds total *(not started)*

Error taxonomy additions: `VECTORSTORE_UNAVAILABLE` (→ degrade to FTS-only retrieval +
flag) *(implemented)*, `RECONCILIATION_MISMATCH` (fails ingestion run) *(implemented)*,
`VERIFIER_REJECTED` (regenerate once → refuse), `AGENT_BUDGET_EXCEEDED` (answer from
evidence gathered so far or refuse)

Config additions: `MILVUS_URI`, `MILVUS_COLLECTION`, `VECTORSTORE_MODE`
(pgvector|milvus) *(implemented)*, `AGENT_MAX_LLM_CALLS`, `AGENT_TOKEN_BUDGET`

Test plan additions: Testcontainers-Milvus integration (upsert + reconciliation +
predicate-filtered search) *(implemented)*; golden set for sub-question decomposition;
Verifier rejection-rate tracked in CI — sustained >10–15% on golden set triggers
fallback to decomposition-only single pass
