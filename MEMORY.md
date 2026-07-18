# 🧠 MEMORY.md — driver-insights session memory

> **Purpose:** Session-persistent memory for Claude ↔ Yash on driver-insights. Local-file analogue of the Sahay Memory & Checkpoints page.
> **Protocol (v1, 2026-07-19):**
> **Boot:** Read this file first, every session (it's local — read it fully). Standing Context = **synced cache**; owner sources are canonical and win conflicts — correct the cache at commit. Owners: **Notion design pages** (design), **repo code + README** (implementation reality), **this file** (decisions + session state). Never re-ask Yash to explain the project. Exception: a message prefixed **`quick:`** skips the boot read (throwaway questions only — no design edits or memory writes under `quick:`).
> **Work:** Fetch Notion pages only when their content is under discussion; no mid-session Notion writes. Maintain an in-chat **Pending Updates ledger** (`[target] → [change]`); if it exceeds ~10 entries or the session runs long, append it here as a **"WIP — uncommitted"** block (loss insurance only; this append is **pre-approved** — the no-writes-without-approval rule doesn't apply to it).
> **Commit** (proposed at 5+ ledger entries; Yash triggers anytime with "commit"): show ledger → apply edits here + queue approved Notion syncs → Decision Log rows → Open Items → checkpoint → refresh Standing Context → delete WIP block. Committing this file to git is a separate, normal-approval action.
> **Retention:** Latest Checkpoints holds **max 2**; on overflow, compress the oldest to one line in the Session Index. Decision Log holds **max 10 rows**; overflow moves the oldest rows to `MEMORY_ARCHIVE.md` (create on first overflow). Git history is the deep backup — compression loses nothing permanently. Anything with a lifespan >2 sessions lives in Open Items / Decision Log / Standing Context — **never only in a checkpoint**.
> **Consistency:** Decision Log, archive, and Session Index are append-only. One owner per fact; everywhere else summary + link — flag duplication, never edit a fact twice. Any HLD/LLD-affecting change queues a Notion sync note in the ledger (Notion write only after approval). New non-obvious terms queue a Terminology entry (§6).

# 1. Standing Context (synced cache — edit in place at commit)

**Architecture decision state:**
- **Approach B selected (Yash, 2026-07-18): Milvus 2.6 vector serving + bounded 5-stage agent orchestration.** Postgres 16 stays system of record (catalog, FTS, lineage, doc versions, rule cards, audit); Milvus standalone on AKS is vector serving only. Agent DAG = explicit state machine in core, no agent framework: Planner (2–5 typed sub-questions, temp 0) → parallel RetrievalWorkers (emit immutable Evidence IDs, never prose) → GapChecker (max 1 extra round) → Synthesizer (evidence-pool-only, claim→evidence map) → Verifier (NLI, temp 0; strip / regenerate-once / fail-loud). Per-request LLM call + token budgets; full trace persisted.
- **Approach A (pgvector single-store, single-pass) = documented fallback.** Revisit checkpoint: measure embedding count at end of M1; if < ~5M vectors, reverting to A is the recommendation. Keep A code paths alive (`PgVectorStore`, `VECTORSTORE_MODE=pgvector`).
- Retrieval (B): Milvus ANN top-40 (always filtered `doc_version_id IN (active)`) + Postgres FTS top-40 → RRF **in Java** → citation hydration from Postgres. Milvus down ⇒ FTS-only + banner. Ingestion (B): Postgres commits first → Milvus upsert → ReconciliationStep (count/checksum per doc_version) → mismatch fails run.
- **Pending, NOT approved: "explain-only pivot"** (drop query gateway; answers become lineage explanations). Discussed 2026-07-18 only. All design pages assume the gateway exists. Do not implement or document without explicit approval.

**Stack (owner: Notion 03 · HLD):** Java 21 + Spring Boot 3.x (virtual threads) · Spring AI · Azure OpenAI GPT-5.x or Claude via AI Foundry (swappable) · text-embedding-3-large (3072-d) · PostgreSQL 16 + pgvector (Azure Flexible Server) · Milvus 2.6 · Python 3.12 + FastAPI + sqlglot sidecar (ingestion-path only, never query path) · Apache POI · JDBC/HikariCP + HiveServer2/Spark Thrift · React + TS · Entra ID OIDC (user/reviewer/admin) · AKS · Flyway · Resilience4j · Micrometer→Prometheus/Grafana, JSON logs→Splunk, OTel · Key Vault CSI · RAGAS CI gate from M2.
**Deliberate exclusions** (don't reintroduce without concrete justification): Kafka (job table suffices) · Elasticsearch (pgvector+FTS covers corpus) · Trino (Thrift/JDBC suffices) · agent frameworks (explicit state machine).

**Key algorithm constants (owner: Notion 05 · LLD Detailed):** RRF `score(d)=Σ 1/(60+rank_i(d))`, vector top-40 + FTS top-40 → top-8. Verified-query selection threshold cosine ≥ 0.78 (calibrate on golden set in M2). Gateway: 30s timeout, 500-row cap. Extractor emits structured canonical rules (driver_key, kind, branches, joins) — composer receives structure, not free text.

**Error taxonomy (owner: Notion 04 · LLD Skeleton):** `INGEST_FETCH_FAILED` · `INGEST_PARSE_FAILED` · `EXTRACTOR_UNAVAILABLE` · `RETRIEVAL_EMPTY` · `GATEWAY_TIMEOUT` · `GATEWAY_DENIED` · `LLM_UNAVAILABLE` · `ANSWER_UNGROUNDED` + Approach B: `VECTORSTORE_UNAVAILABLE` · `RECONCILIATION_MISMATCH` · `VERIFIER_REJECTED` · `AGENT_BUDGET_EXCEEDED`. Retries (backoff+jitter ×3) on Confluence/LLM/sidecar; none on data-layer queries. One in-flight ingestion run per module (409).

**Repo layout (owner: Notion 04; summary):** `app/…/core/{spi, ingestion, catalog, retrieval, vectorstore, orchestrator, gateway, review, api, security, config}` + `modules/drivers/` · `extractor/` (Python sidecar) · `ui/` · `db/migrations/` · `evals/` · `docker/`. Config env: `DB_URL, LLM_ENDPOINT, LLM_DEPLOYMENT, EMBED_DEPLOYMENT, CONFLUENCE_BASE_URL, EXTRACTOR_URL, DATA_SOURCES_JSON, OIDC_*, MILVUS_URI, MILVUS_COLLECTION, VECTORSTORE_MODE, AGENT_MAX_LLM_CALLS, AGENT_TOKEN_BUDGET`.

**Quality gates (owner: Notion 04):** ArchUnit modules→core · Testcontainers (Postgres+pgvector, Milvus) + WireMock · extractor golden SQL corpus per dialect (Hive, Spark, T-SQL, Postgres) · RAGAS from M2: faithfulness ≥ 0.85, correctness ≥ 0.8 · Verifier rejection >10–15% sustained ⇒ fall back to decomposition-only single pass · k6 smoke @ 20 concurrent chats.

**Status:** POC built and verified — mock embeddings; composer modes mock/anthropic/azure-openai; upload-only connectors; no auth. Git repo **local, not pushed**. POC predates the Approach B decision → code has Approach A single-pass shape; VectorStore SPI + agent pipeline are future work. Gap list: repo README (owner for implementation reality).
**Milestones (owner: Notion 02):** M1 catalog+ingestion+extractor+review console+golden set → M2 RAG-only Q&A live + RAGAS gate → M3 query gateway + data-grounded answers → M4 second module (SPI proof) → M5 hardening.

**Doc map (Notion = design canon; writes need approval):**
| Page | URL |
|---|---|
| Driver Calculation (parent) | https://app.notion.com/p/39d45fbc086e81c4b02ac0658ca1329e |
| 01 · Base Idea & Requirements | https://app.notion.com/p/39d45fbc086e81c5b0e5fc4d9ff35956 |
| 02 · Action Plan & Milestones | https://app.notion.com/p/39d45fbc086e8136a7eacb55c8cd5d77 |
| 03 · HLD & Tech Stack (A/B decision record) | https://app.notion.com/p/39d45fbc086e81b1a28cc3db475ab3fc |
| 04 · LLD Skeleton (tree, tables, API, contracts, A/B deltas) | https://app.notion.com/p/39d45fbc086e8155bf35f58d77ffa54a |
| 05 · LLD — Detailed Design & Diagrams | https://app.notion.com/p/39d45fbc086e81e4bad6d0382602434b |

# 2. Decision Log (append-only · max 10 rows · overflow → MEMORY_ARCHIVE.md)

| Date | Decision | Alternatives rejected | Trade-off accepted |
|---|---|---|---|
| ~Jul 2026 | Semantic catalog spine + verified/templated queries only; no free-form NL2SQL | Pure RAG; open NL2SQL | More ingestion engineering; flexibility traded for trustable correctness |
| ~Jul 2026 | Minimal infra baseline: no Kafka/Elasticsearch/Trino | Full streaming/search stack | ~200 lines of owned rank-fusion code; job table over broker |
| ~Jul 2026 | Manual-trigger, hash-gated ingestion | Scheduled/streaming ingestion | Staleness owned by the user; surgical per-doc updates |
| ~Jul 2026 | Single deployable, Module SPI, modules→core one-way (ArchUnit) | Microservice per domain | Shared release cycle/blast radius; right for <10 concurrent users |
| 2026-07-18 | **Approach B: Milvus 2.6 vector serving + 5-stage agent DAG**; Postgres stays system of record; A = fallback below ~5M vectors (measure at end of M1) | A: pgvector single-store, single-pass | Second stateful system; dual-store reconciliation; RRF leaves SQL; 5–10 LLM calls/answer; doubled eval surface |
| 2026-07-18 | Agent orchestration = explicit state machine in core, hard-capped (Planner≤2 rounds, GapCheck≤1, budgets), temp-0 planner/verifier, evidence-ID-only handoffs | LangGraph/agent frameworks; unbounded agent loops | Framework conveniences forgone for determinism + eval-ability |
| 2026-07-19 | Memory system: local `MEMORY.md` (this file) replaces a Notion memory page; CLAUDE.md = stable rules only, living state here; git history = deep backup | Notion memory page (Sahay pattern); everything inline in CLAUDE.md | Memory not visible in Notion; mitigated by doc map + sync notes |

# 3. Open Items / Known Issues

- [ ] **Explain-only pivot** — pending Yash decision; design pages currently assume the gateway. Blocks nothing yet; blocks M3 design finalization.
- [ ] **Milvus revisit checkpoint** — measure actual embedding count at end of M1; < ~5M vectors ⇒ recommend reverting to Approach A.
- [ ] Notion page 04 title says "pending approval" while page 05 states "Skeleton approved" — reconcile (one-line Notion edit, needs approval).
- [ ] POC → Approach B migration not started: VectorStore SPI, agent pipeline, real embeddings, Confluence connector, Entra auth. Full gap list: repo README.
- [ ] Git repo not pushed to remote (push = approval-gated).
- [ ] Verified-query threshold 0.78 uncalibrated — calibrate on golden set in M2.
- [ ] Golden Q&A set (~30–50 real admin questions) not built — M1 deliverable, prerequisite for the M2 RAGAS gate.
- [ ] CLAUDE.md §Commands empty — populate from Makefile/compose once active build starts.

# 4. Latest Checkpoints (rolling — max 2 full entries, newest first)

## 2026-07-19 · Session 1 — CLAUDE.md + memory system bootstrap
**Session summary:**
- Read all four live Notion design pages; generated repo `CLAUDE.md` grounded in them (invariants, working rules, Approach B decision state, POC-drift warning, doc map).
- Adopted the Sahay memory protocol locally: split CLAUDE.md (stable rules) from `MEMORY.md` (this file — protocol v1, Standing Context, Decision Log, Open Items, checkpoints, Session Index); archive file deferred to first overflow; git history designated deep backup.
- Flagged doc inconsistency (04 title vs 05 statement) → Open Item.
**Decisions made:** memory-system row (Decision Log).
**Artifacts created/updated:** `CLAUDE.md` (rewritten slim), `MEMORY.md` (new). No Notion writes.
**Next session candidates:**
1. Reconcile page 04 title (needs approval — one Notion edit)
2. Populate CLAUDE.md §Commands from the actual repo
3. Plan POC → Approach B migration order (VectorStore SPI first vs agent pipeline first)
4. Explain-only pivot: pros/cons write-up to force the pending decision

# 5. Session Index (append-only, one line per rolled-out session)

_(empty — populated as checkpoints roll out)_

# 6. Terminology (queue non-obvious terms here; owner for definitions)

- **Rule card** — reviewed, structured representation of one extracted calculation rule; only `approved` cards are retrieval-eligible.
- **Verified query** — parameterized SQL template with NL text + embedding; the only thing the gateway will execute.
- **Evidence (Approach B)** — immutable artifact reference (chunk / rule_card / lineage / schema + doc_version) exchanged between agents by ID, never as prose.
- **Stale** — approved artifact whose source doc version changed; excluded from answers until re-reviewed.

---
*Checkpoint template:* **Session summary / Decisions made / Artifacts created-updated / Next session candidates**
