# 02 · Action Plan & Milestones

## Approach

Build a **semantic catalog** as the spine — a structured registry of drivers, parsed
calculation rules, table bindings, and verified queries — rather than pure RAG over raw
docs. RAG handles unstructured context; a governed read-only query gateway fetches live
evidence; an orchestrator routes each question (catalog → vector retrieval → data) and
composes a cited plain-English answer. Everything is namespaced by module.

> **Update 2026-07-19 — explain-only pivot approved (Yash):** live-evidence fetching is
> removed from the answer path. Answers explain how a driver is calculated and how it
> changed across document versions (rule + dictionary + version lineage, numbers only
> from approved rule cards). The query gateway component below is superseded for the
> answer path (code kept in-repo, unwired, for cheap revert); M3 is redefined
> accordingly. Decision record: [03 · HLD](03-hld.md).

## Major components

- **Ingestion connectors** — Confluence (REST API), document upload, Excel (Apache POI,
  named tabs), **schema harvester** (DDL / information_schema from SQL + Hadoop)
- **Logic extractor (Python sidecar)** — SQL → sqlglot AST → canonical rule objects
  (thresholds, CASE mappings, column lineage) → LLM-drafted English → human review queue
- **Semantic catalog (PostgreSQL)** — drivers, rules, synonyms, table bindings, verified
  queries, doc versions, provenance
- **Hybrid retrieval** — vector ANN (pgvector or Milvus behind the VectorStore SPI) +
  Postgres tsvector FTS, fused with reciprocal rank fusion
- **Query gateway** — read-only JDBC; allow-listed schemas, statement timeouts, row caps;
  parameterized verified queries only — *superseded for the answer path 2026-07-19*
- **Orchestrator** — intent classification → module routing → catalog lookup →
  lineage assembly → grounded, cited answer
- **UI** — chat + provenance panel + review console + module/ingestion admin
- **Module registry** — SPI-based, auto-discovered via Spring component scanning

## Milestones

- **M1** — Catalog schema, manifest-driven ingestion (Confluence + Excel + schema
  harvester), logic extractor, review console; build golden Q&A set (~30–50 real admin
  questions)
- **M2** — Dictionary Q&A live (RAG-only, cited); **RAGAS golden-set CI gate starts here**
- **M3** — **Redefined 2026-07-19 (explain-only decision):** lineage-answer depth —
  rule-change narratives across doc versions (implemented in POC), multi-driver /
  multi-hop explanations, provenance UI polish. ~~Query gateway + data-grounded answers
  with row-level evidence~~ (out of the answer path; revisit only if live-data grounding
  is re-approved)
- **M4** — Second module onboarded as proof of the Module SPI
- **M5** — Hardening: audit, RBAC polish, drift-detection job

## Standards-review additions (July 2026)

1. **Synonym library + routing-failure feedback loop** — synonyms per driver;
   misrouted/unanswered questions land in review queue and feed the catalog
2. **Golden query pairs** — verified queries stored with NL equivalents + embeddings;
   reviewer corrections become new golden pairs
3. **Schema harvesting as first-class ingestion source** — sqlglot rule/lineage
   extraction must be schema-aware to resolve columns correctly
4. **Evals moved from M5 → M2** — layered metrics (retrieval precision/recall,
   faithfulness/groundedness, answer correctness) as CI gate
5. **Evolution path beyond templates = constrained intermediate representation**
   (semantic-layer-mediated query compiled deterministically to SQL), *not* free-form
   NL2SQL; catalog descriptions treated as code under review (no question-specific hints)

## Trade-offs accepted

- Verified/templated queries over open NL2SQL at launch: flexibility traded for
  trustable correctness
- Structured catalog over pure RAG: more ingestion engineering, deterministic auditable
  answers
- Manual-trigger ingestion: staleness owned by the user, surgical per-document updates
- Single deployable (all modules in one Spring Boot app): shared release cycle and blast
  radius, right for <10 concurrent users; SPI boundary allows later split
- No Kafka (job table suffices), no Elasticsearch (pgvector + FTS at this corpus size;
  ~200 lines of rank-fusion code owned in exchange)

## Out of scope

Modifying drivers/jobs · BI/dashboard replacement · free-form ad-hoc SQL from users ·
non-English
