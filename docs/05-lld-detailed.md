# 05 · LLD — Detailed Design & Diagrams

Skeleton approved — this page is the detailed low-level design. Companion to
[04 · LLD Skeleton](04-lld-skeleton.md) (structure checklist) and
[03 · HLD](03-hld.md) (system view).

> **Update 2026-07-19 — explain-only pivot approved (Yash):** the query gateway /
> verified-query execution is removed from the answer path. §3's data-grounded
> sequence and §6's verified-query selection are superseded: answers are lineage
> explanations composed from approved rule cards, dictionary chunks, and the rule's
> version history (stale predecessors cited as `rule-history`), with numbers only from
> approved rule cards — live data is never queried. §3a shows the implemented
> explain-only sequence. The gateway guardrails in §6 remain documented for the
> unwired code kept in-repo for cheap revert. Decision record: [03 · HLD](03-hld.md).

## 1. Module SPI — class design

Core never imports from `modules/*`; ArchUnit enforces the direction in CI. A module
ships a descriptor plus only the implementations that differ from core defaults.

```mermaid
classDiagram
    direction LR
    class ModuleDescriptor {
        +moduleId() String
        +displayName() String
        +routingDescription() String
        +seedSynonyms() List
    }
    class SourceConnector {
        +supports(SourceType) boolean
        +fetch(ManifestEntry) RawDocument
    }
    class LogicExtractor {
        +extract(RawSql, SchemaContext) RuleDraft
    }
    class QueryTemplateProvider {
        +templates() List
    }
    class SchemaBinding {
        +allowedSchemas() Set
        +ownedTables() Set
    }
    class IngestionRunService {
        +trigger(moduleId, scope) RunId
    }
    class IntentRouter {
        +route(question) RoutedIntent
    }
    class HybridRetriever {
        +retrieve(q, moduleId, k) List
    }
    class VectorStore {
        +upsert(chunks)
        +search(embedding, moduleId, k) List
        +deleteForDocVersions(ids)
        +countForDocVersion(id) long
    }
    class AnswerComposer {
        +compose(q, evidence) StreamedAnswer
    }
    IngestionRunService --> SourceConnector : resolves per manifest entry
    IngestionRunService --> LogicExtractor : sends Excel SQL
    IngestionRunService --> VectorStore : serving-copy upsert + reconciliation
    IntentRouter --> ModuleDescriptor : classifies over all descriptors
    HybridRetriever --> VectorStore : ANN leg (pgvector or Milvus)
    AnswerComposer --> HybridRetriever : rule cards and chunks
```

*(Pre-pivot classes `EvidenceFetcher` and `QueryGateway` removed from the diagram —
superseded 2026-07-19; the gateway code remains in-repo, unwired. `VectorStore` added —
implemented in the POC.)*

**Onboarding a new module** = new directory under `modules/` with: `XModuleDescriptor`
(@Component), `manifest.yaml`, `x-queries.yaml`; custom `SourceConnector` /
`LogicExtractor` only if the defaults don't fit. Spring component scan wires it; no
core edits.

## 2. Data model — ER diagram

```mermaid
erDiagram
    MODULE ||--o{ SOURCE_DOCUMENT : has
    MODULE ||--o{ VERIFIED_QUERY : owns
    MODULE ||--o{ SYNONYM : owns
    MODULE ||--o{ SCHEMA_SNAPSHOT : harvests
    MODULE ||--o{ INGESTION_RUN : triggers
    SOURCE_DOCUMENT ||--o{ DOCUMENT_VERSION : versioned_as
    INGESTION_RUN ||--o{ DOCUMENT_VERSION : produced
    DOCUMENT_VERSION ||--o{ EXTRACTED_QUERY : contains
    DOCUMENT_VERSION ||--o{ CHUNK : chunked_into
    EXTRACTED_QUERY ||--o{ RULE_CARD : yields

    MODULE {
        uuid id PK
        text name
        jsonb descriptor_json
        text status
    }
    SOURCE_DOCUMENT {
        uuid id PK
        uuid module_id FK
        text source_type
        text external_ref
        uuid current_version_id FK
    }
    DOCUMENT_VERSION {
        uuid id PK
        uuid document_id FK
        int version_no
        text content_hash
        uuid ingestion_run_id FK
        timestamptz ingested_at
    }
    EXTRACTED_QUERY {
        uuid id PK
        uuid doc_version_id FK
        text tab_name
        text raw_sql
        text dialect
        text parse_status
    }
    RULE_CARD {
        uuid id PK
        uuid extracted_query_id FK
        text driver_key
        jsonb canonical_rule_json
        text english_text
        text review_status
        uuid superseded_by FK
    }
    CHUNK {
        uuid id PK
        uuid doc_version_id FK
        uuid module_id FK
        text content
        vector embedding
        tsvector tsv
    }
    VERIFIED_QUERY {
        uuid id PK
        uuid module_id FK
        text nl_text
        text sql_template
        jsonb params_json
        vector embedding
        text origin
    }
```

Supporting tables (kept off the diagram for readability): `ingestion_run`,
`routing_failure`, `golden_qa`, `answer_audit` — fields as listed in the skeleton page.
In Milvus mode the `chunk.embedding` column additionally feeds a serving copy
(collection with chunk_id / doc_version_id / module_id scalars), count-reconciled per
doc version.

## 3. Sequence — data-grounded answer — **superseded 2026-07-19** (kept for revert reference)

```mermaid
sequenceDiagram
    autonumber
    participant U as Admin UI
    participant C as ChatController
    participant R as IntentRouter
    participant H as HybridRetriever
    participant E as EvidenceFetcher
    participant G as QueryGateway
    participant L as LLM
    U->>C: POST /chat (SSE open)
    C->>R: route(question)
    R->>L: classify intent + module
    L-->>R: DATA_GROUNDED, module=drivers
    C->>H: retrieve(q, drivers, k=8)
    Note over H: RRF over pgvector cosine + tsvector FTS,<br/>latest doc versions only
    H-->>C: rule cards + chunks
    C->>E: fetch(intent, ruleCards)
    E->>E: match verified_query by embedding similarity
    alt template found above threshold
        E->>G: execute(template, bound params)
        Note over G: read-only tx, 30s timeout,<br/>500-row cap, schema allow-list
        G-->>E: ResultSetSnapshot
    else no template qualifies
        E-->>C: no live evidence (flag)
        Note over C: degrade to semantic answer + banner
    end
    C->>L: compose(question, rules, rows)
    Note over L: numbers verbatim from rows only,<br/>groundedness self-check
    L-->>C: streamed answer + claim-to-evidence map
    C-->>U: SSE tokens + citations (doc version, rule, query id, rows)
    C->>C: write answer_audit (correlation id)
```

## 3a. Sequence — explain-only answer (implemented in POC, 2026-07-19)

```mermaid
sequenceDiagram
    autonumber
    participant U as Admin UI
    participant C as ChatController
    participant H as HybridRetriever
    participant V as VectorStore (pgvector | Milvus)
    participant D as Postgres (system of record)
    participant L as LLM (optional rewrite)
    U->>C: POST /chat
    C->>H: retrieve(q, module, k)
    H->>V: search(embedding, moduleId, top-40)
    alt vector store up
        V-->>H: ranked chunk ids + scores
        H->>D: hydrate content + provenance by chunk id
    else vector store down
        Note over H: VECTORSTORE_UNAVAILABLE logged,<br/>retrievalDegraded = true
    end
    H->>D: FTS top-40 (tsvector)
    H->>H: reciprocal rank fusion -> top-k evidence
    C->>D: approved rule cards + ruleCardHistory(driver)
    Note over C: approved card + stale predecessors<br/>= version lineage
    C->>L: compose(question, chunks, rule history)
    Note over L: numbers verbatim from rule cards only,<br/>no live data, change narrative across versions
    L-->>C: answer
    C-->>U: answer + citations (dictionary | rule | rule-history) + retrievalDegraded
    C->>C: write answer_audit (correlation id)
```

## 4. Sequence — manual ingestion with hash skip

```mermaid
sequenceDiagram
    autonumber
    participant A as Admin UI
    participant I as IngestController
    participant S as IngestionRunService
    participant X as SourceConnector
    participant P as Python Sidecar
    participant D as Postgres
    participant V as VectorStore
    A->>I: POST /modules/drivers/ingest
    I->>S: trigger(drivers, full manifest)
    S-->>I: 202 runId
    loop each manifest entry
        S->>X: fetch(entry)
        X-->>S: RawDocument
        S->>S: SHA-256 hash
        alt hash unchanged
            S->>D: mark skipped in run report
        else changed or new
            S->>D: insert document_version vN+1
            S->>V: deleteForDocVersions(superseded)
            S->>D: chunk + embed + tsv (this doc only)
            S->>V: upsert serving copies
            S->>V: countForDocVersion == chunk count?
            Note over S,V: mismatch -> RECONCILIATION_MISMATCH,<br/>run fails loudly
            opt Excel source with SQL tabs
                S->>P: POST /extract (sql, dialect, schema snapshots)
                P-->>S: canonical rules + english draft + lineage
                S->>D: rule_card status=pending review
                S->>D: prior approved cards for this doc -> stale
            end
        end
    end
    S->>D: finalize run report (changed / skipped / failed)
    A->>I: GET /ingestions/runId
    I-->>A: report
```

## 5. Rule card lifecycle

```mermaid
stateDiagram-v2
    [*] --> pending : extractor drafts card
    pending --> approved : reviewer approves
    pending --> rejected : reviewer rejects (reason logged)
    approved --> stale : source doc version changes
    stale --> pending : re-extracted against new version
    approved --> superseded : newer approved card for same driver_key
    rejected --> [*]
    superseded --> [*]
```

Only `approved` cards are eligible for retrieval; `stale` cards are excluded from
answers the moment the new doc version lands — correctness beats availability for that
window. **Since the explain-only decision, `stale` cards have a second life: they feed
the version-lineage narrative via `ruleCardHistory` and are cited as `rule-history`.**
*(POC implements pending/approved/rejected/stale; `superseded` not yet.)*

## 6. Algorithms & contracts — details that matter

**Reciprocal rank fusion:** `score(d) = Σ 1/(60 + rank_i(d))` over the vector list
(top-40, cosine) and FTS list (top-40, ts_rank). Top-k=8 evidence items proceed.
Constant 60 is the standard default; tune only with eval data. *(In dual-store mode
RRF runs in Java — implemented — with ANN hits hydrated from Postgres in rank order.)*

**Verified-query selection** *(superseded 2026-07-19 — kept for revert)*: cosine
similarity between question embedding and `verified_query.embedding`; threshold 0.78
(calibrate on golden set in M2). Below threshold → no execution, degraded answer.
Parameter binding is strictly typed from `params_json`; unbound or extra params →
`GATEWAY_DENIED`. *POC interim: deterministic driver-key matching against the
question, falling back to the first approved card.*

**Composer prompt contract (enforced, not aspirational):**

1. Answer only from supplied evidence blocks; every numeric token must appear verbatim
   in an approved rule card
2. Each claim tagged with evidence IDs → CitationBuilder validates the map; unmapped
   claims → `ANSWER_UNGROUNDED` → one retry → refuse with explanation
3. Plain-English register: no SQL, no table names in the main answer body (they live
   in the provenance panel)
4. *(added 2026-07-19)* Never claim knowledge of current data values — the system does
   not query live data; version-change narratives quote prior rule text verbatim

**Guardrail enforcement points** *(unwired gateway code — kept for revert)*: read-only
enforced three ways — read-only DB accounts (primary), `Connection.setReadOnly(true)`,
and a statement-type check (SELECT/WITH only) before execution.

**Extractor canonical rule shape:**

```json
{
  "driver_key": "product_weight_class",
  "kind": "case_mapping",
  "input": {"table": "dw.product_dim", "column": "weight_kg"},
  "branches": [
    {"when": "> 25", "then": "heavy"},
    {"when": "<= 25", "then": "light"}
  ],
  "joins": ["dw.product_dim -> dw.driver_fact ON product_id"],
  "warnings": []
}
```

This structured form — not free text — is what the composer receives, which is why
explanations stay deterministic across phrasings of the same question.

## Approach B addendum — Milvus + agent orchestration (added 2026-07-18)

Decision record and layer-by-layer comparison: [03 · HLD](03-hld.md) § "Vector store &
orchestration — two approaches". Structural deltas (tree, tables, contracts, errors,
config): [04 · LLD Skeleton](04-lld-skeleton.md) § "Approach A vs Approach B deltas".
This page's §1–§6 remain the Approach A baseline; the sequence-level changes for
Approach B:

**Answer flow (replaces the single-pass flow when the agent pipeline lands):**

```mermaid
flowchart TB
    Q[Question + correlation ID] --> P[Planner: 2-5 typed sub-questions, temp 0]
    P --> W1[RetrievalWorker 1]
    P --> W2[RetrievalWorker 2]
    P --> Wn[RetrievalWorker n]
    W1 --> EP[(Evidence pool: artifact IDs only)]
    W2 --> EP
    Wn --> EP
    EP --> GC{Gap check - coverage vs sub-questions}
    GC -->|gap found, once max| W1
    GC -->|covered| SY[Synthesizer: evidence-pool-only, claim-to-evidence map]
    SY --> V{Verifier: NLI faithfulness, temp 0}
    V -->|pass| A[Answer + citations + agent trace]
    V -->|fail| R[Strip claims or regenerate once, then fail loud]
```

Each RetrievalWorker: Milvus ANN top-40 (filtered doc_version_id IN active) + Postgres
FTS top-40 → RRF in app layer → citation hydration from Postgres.

**Implementation status (2026-07-19):** the vector-serving half is implemented in the
POC — `VectorStore` SPI (`PgVectorStore` + `MilvusVectorStore`; Milvus 2.6.20
standalone, Java SDK 2.6.22), `VECTORSTORE_MODE` toggle, Postgres-first ingest + count
reconciliation, startup backfill of an empty collection from Postgres, FTS-only
degradation on Milvus outage; verified end-to-end in both modes. The agent DAG is not
started.

**Ingestion flow:** implemented as drawn in §4 — Postgres write commits first →
`VectorStore.upsert` → reconciliation (count per doc_version across stores) → mismatch
fails the run with `RECONCILIATION_MISMATCH`.

**Degraded modes:** Milvus unavailable → FTS-only retrieval + `retrievalDegraded` flag
*(implemented)*; agent budget exceeded → answer from gathered evidence or refuse;
verifier rejection → regenerate once → refuse.

**Diagrams to redraw when the agent pipeline starts:** deployment diagram (+ Milvus
standalone pod/PVC), ER diagram (+ evidence, agent_trace, answer_audit columns),
sequence diagram (5-stage DAG above replaces the single-pass sequence).
