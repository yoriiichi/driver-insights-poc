# 🧠 MEMORY.md — driver-insights session memory

> **Purpose:** Session-persistent memory for Claude ↔ Yash on driver-insights. Local-file analogue of the Sahay Memory & Checkpoints page.
> **Protocol (v2, 2026-07-19 — Notion retired; design canon moved to repo `docs/`):**
> **Boot:** Read this file first, every session (it's local — read it fully). Standing Context = **synced cache**; owner sources are canonical and win conflicts — correct the cache at commit. Owners: **repo `docs/*`** (design canon), **repo code + README** (implementation reality), **this file** (decisions + session state). Frozen Notion pages are historical only — never current. Never re-ask Yash to explain the project. Exception: a message prefixed **`quick:`** skips the boot read (throwaway questions only — no design edits or memory writes under `quick:`).
> **Work:** Read `docs/*` pages when their content is under discussion; design-doc edits follow the design-change rule (propose → approve → edit docs + code together). Maintain an in-chat **Pending Updates ledger** (`[target] → [change]`); if it exceeds ~10 entries or the session runs long, append it here as a **"WIP — uncommitted"** block (loss insurance only; this append is **pre-approved** — the no-writes-without-approval rule doesn't apply to it).
> **Commit** (proposed at 5+ ledger entries; Yash triggers anytime with "commit"): show ledger → apply edits here + approved `docs/*` syncs → Decision Log rows → Open Items → checkpoint → refresh Standing Context → delete WIP block. Committing files to git is a separate, normal-approval action.
> **Retention:** Latest Checkpoints holds **max 2**; on overflow, compress the oldest to one line in the Session Index. Decision Log holds **max 10 rows**; overflow moves the oldest rows to `MEMORY_ARCHIVE.md` (create on first overflow). Git history is the deep backup — compression loses nothing permanently. Anything with a lifespan >2 sessions lives in Open Items / Decision Log / Standing Context — **never only in a checkpoint**.
> **Consistency:** Decision Log, archive, and Session Index are append-only. One owner per fact; everywhere else summary + link — flag duplication, never edit a fact twice. Any HLD/LLD-affecting change queues a `docs/*` sync note in the ledger. New non-obvious terms queue a Terminology entry (§6).

# 1. Standing Context (synced cache — edit in place at commit)

**Architecture decision state:**
- **Approach B selected (Yash, 2026-07-18): Milvus 2.6 vector serving + bounded 5-stage agent orchestration.** Postgres 16 stays system of record (catalog, FTS, lineage, doc versions, rule cards, audit); Milvus standalone on AKS is vector serving only. Agent DAG = explicit state machine in core, no agent framework: Planner (2–5 typed sub-questions, temp 0) → parallel RetrievalWorkers (emit immutable Evidence IDs, never prose) → GapChecker (max 1 extra round) → Synthesizer (evidence-pool-only, claim→evidence map) → Verifier (NLI, temp 0; strip / regenerate-once / fail-loud). Per-request LLM call + token budgets; full trace persisted.
- **Approach A (pgvector single-store, single-pass) = documented fallback.** Revisit checkpoint: measure embedding count at end of M1; if < ~5M vectors, reverting to A is the recommendation. Keep A code paths alive (`PgVectorStore`, `VECTORSTORE_MODE=pgvector`).
- Retrieval (B): Milvus ANN top-40 (always filtered `doc_version_id IN (active)`) + Postgres FTS top-40 → RRF **in Java** → citation hydration from Postgres. Milvus down ⇒ FTS-only + banner. Ingestion (B): Postgres commits first → Milvus upsert → ReconciliationStep (count/checksum per doc_version) → mismatch fails run.
- **Explain-only pivot APPROVED (Yash, 2026-07-19):** no live-data queries in answers — the gateway is unwired from the answer path (code + `datalayer` schema kept in repo for one-line revert). Answers = approved rule + dictionary + version-lineage narrative ("changed in vN: previously …"); the only numbers allowed are those frozen in approved rule cards. Design docs synced 2026-07-19 (dated supersession banners in `docs/01–05`); M3 redefined to lineage-answer depth in `docs/02-action-plan.md`.

**Stack (owner: docs/03-hld.md):** Java 21 + Spring Boot 3.x (virtual threads) · Spring AI · Azure OpenAI GPT-5.x or Claude via AI Foundry (swappable) · text-embedding-3-large (3072-d) · PostgreSQL 16 + pgvector (Azure Flexible Server) · Milvus 2.6 · Python 3.12 + FastAPI + sqlglot sidecar (ingestion-path only, never query path) · Apache POI · JDBC/HikariCP + HiveServer2/Spark Thrift · React + TS · Entra ID OIDC (user/reviewer/admin) · AKS · Flyway · Resilience4j · Micrometer→Prometheus/Grafana, JSON logs→Splunk, OTel · Key Vault CSI · RAGAS CI gate from M2.
**Deliberate exclusions** (don't reintroduce without concrete justification): Kafka (job table suffices) · Elasticsearch (pgvector+FTS covers corpus) · Trino (Thrift/JDBC suffices) · agent frameworks (explicit state machine).

**Key algorithm constants (owner: docs/05-lld-detailed.md):** RRF `score(d)=Σ 1/(60+rank_i(d))`, vector top-40 + FTS top-40 → top-8. Verified-query selection threshold cosine ≥ 0.78 (calibrate on golden set in M2). Gateway: 30s timeout, 500-row cap. Extractor emits structured canonical rules (driver_key, kind, branches, joins) — composer receives structure, not free text.

**Error taxonomy (owner: docs/04-lld-skeleton.md):** `INGEST_FETCH_FAILED` · `INGEST_PARSE_FAILED` · `EXTRACTOR_UNAVAILABLE` · `RETRIEVAL_EMPTY` · `GATEWAY_TIMEOUT` · `GATEWAY_DENIED` · `LLM_UNAVAILABLE` · `ANSWER_UNGROUNDED` + Approach B: `VECTORSTORE_UNAVAILABLE` · `RECONCILIATION_MISMATCH` · `VERIFIER_REJECTED` · `AGENT_BUDGET_EXCEEDED`. Retries (backoff+jitter ×3) on Confluence/LLM/sidecar; none on data-layer queries. One in-flight ingestion run per module (409).

**Repo layout (owner: docs/04-lld-skeleton.md; summary):** `app/…/core/{spi, ingestion, catalog, retrieval, vectorstore, orchestrator, gateway, review, api, security, config}` + `modules/drivers/` · `extractor/` (Python sidecar) · `ui/` · `db/migrations/` · `evals/` · `docker/`. Config env: `DB_URL, LLM_ENDPOINT, LLM_DEPLOYMENT, EMBED_DEPLOYMENT, CONFLUENCE_BASE_URL, EXTRACTOR_URL, DATA_SOURCES_JSON, OIDC_*, MILVUS_URI, MILVUS_COLLECTION, VECTORSTORE_MODE, AGENT_MAX_LLM_CALLS, AGENT_TOKEN_BUDGET`.

**Quality gates (owner: docs/04-lld-skeleton.md):** ArchUnit modules→core · Testcontainers (Postgres+pgvector, Milvus) + WireMock · extractor golden SQL corpus per dialect (Hive, Spark, T-SQL, Postgres) · RAGAS from M2: faithfulness ≥ 0.85, correctness ≥ 0.8 · Verifier rejection >10–15% sustained ⇒ fall back to decomposition-only single pass · k6 smoke @ 20 concurrent chats.

**Status (2026-07-19):** POC is **dual-mode and explain-only**, verified end-to-end both ways. `VectorStore` SPI implemented: `PgVectorStore` + `MilvusVectorStore` (Milvus 2.6.20 standalone single-container, Java SDK 2.6.22), switched by `VECTORSTORE_MODE` env (default pgvector); Postgres-first ingest + count reconciliation (`RECONCILIATION_MISMATCH` fails run); empty-collection startup backfill from Postgres (flag flips freely); Milvus down ⇒ FTS-only + `retrievalDegraded`. Answers carry rule/rule-history citations and the change narrative; no `executedSql`/`rows`. Still mock embeddings, upload-only connectors, no auth; agent pipeline not started. Git repo **local, not pushed**. Gap list: repo README (owner for implementation reality). Env quirks pinned in repo: Testcontainers `api.version=1.44` for Docker 29; Milvus 2.6 images need `DEPLOY_MODE=STANDALONE` with embedded etcd.
**Milestones (owner: docs/02-action-plan.md):** M1 catalog+ingestion+extractor+review console+golden set → M2 RAG-only Q&A live + RAGAS gate → M3 lineage-answer depth (redefined 2026-07-19; was query gateway) → M4 second module (SPI proof) → M5 hardening.

**Doc map (repo `docs/` = design canon since 2026-07-19; Notion originals frozen, historical only):**
| Doc | Canon (repo) | Frozen Notion original |
|---|---|---|
| Index / overview (was parent page) | `docs/README.md` | https://app.notion.com/p/39d45fbc086e81c4b02ac0658ca1329e |
| 01 · Base Idea & Requirements | `docs/01-requirements.md` | https://app.notion.com/p/39d45fbc086e81c5b0e5fc4d9ff35956 |
| 02 · Action Plan & Milestones | `docs/02-action-plan.md` | https://app.notion.com/p/39d45fbc086e8136a7eacb55c8cd5d77 |
| 03 · HLD & Tech Stack (A/B decision record, explain-only record) | `docs/03-hld.md` | https://app.notion.com/p/39d45fbc086e81b1a28cc3db475ab3fc |
| 04 · LLD Skeleton (tree, tables, API, contracts, A/B deltas, impl status) | `docs/04-lld-skeleton.md` | https://app.notion.com/p/39d45fbc086e8155bf35f58d77ffa54a |
| 05 · LLD — Detailed Design & Diagrams | `docs/05-lld-detailed.md` | https://app.notion.com/p/39d45fbc086e81e4bad6d0382602434b |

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
| 2026-07-19 | **Explain-only pivot approved**: answers never query live data; gateway unwired (code kept for cheap revert); answers = rule + dictionary + version-lineage narrative | Keep M3 live-data grounding; `ANSWER_MODE` toggle for both behaviors | Answers cannot cite current row values — only rule-frozen numbers; "what is X's weight?" is out of scope by design |
| 2026-07-19 | **Notion retired; design canon migrated to repo `docs/`** (01–05 + index, stale parts updated to implementation reality); memory protocol v2 | Keep Notion as canon; dual-maintain both | Design docs now reviewed via git only; frozen Notion pages could mislead if stumbled upon (marked historical in doc map) |

# 3. Open Items / Known Issues

- [x] **Notion sync for explain-only pivot** — DONE 2026-07-19 (approved by Yash): 03 decision record + answer flow rewritten; 04 supersession banner (+ SPI implementation status); 05 intro banner, §3 marked superseded, Approach B addendum status; 02 approach note + M3 redefined to lineage-answer depth.
- [ ] **Milvus revisit checkpoint** — measure actual embedding count at end of M1; < ~5M vectors ⇒ recommend reverting to Approach A (both code paths now live behind `VECTORSTORE_MODE`, so the revert is a config change).
- [x] Notion page 04 title inconsistency — **moot 2026-07-19**: Notion retired; `docs/04-lld-skeleton.md` carries no status suffix and `docs/README.md` records "skeleton approved (per 05; the old Notion 04 title was stale)".
- [ ] Frozen Notion pages carry no "migrated" banner — anyone landing there could mistake them for current. Optional one-time Notion write if it ever matters.
- [ ] POC → Approach B remaining gaps: agent pipeline (5-stage DAG), real embeddings, Confluence connector, Entra auth. VectorStore SPI + Milvus serving **done 2026-07-19**. Full gap list: repo README.
- [ ] Git repo not pushed to remote (push = approval-gated).
- [ ] Verified-rule selection threshold 0.78 uncalibrated — calibrate on golden set in M2 (POC uses driver-key matching meanwhile).
- [ ] Golden Q&A set (~30–50 real admin questions) not built — M1 deliverable, prerequisite for the M2 RAGAS gate.
- [ ] Migrate app tests to Testcontainers 2.x and drop the `docker-java.properties` `api.version=1.44` pin (Docker Engine 29 workaround).

# 4. Latest Checkpoints (rolling — max 2 full entries, newest first)

## 2026-07-19 · Session 3 — Notion → repo docs migration
**Session summary:**
- Yash decided to stop using Notion. Migrated all six design pages into repo `docs/` (`README.md` index + `01-requirements` … `05-lld-detailed`) at full fidelity — mermaid diagrams, tables, decision records — and **updated everything stale w.r.t. the implemented POC**: 01 got the explain-only supersession banner (FR-2/FR-5/NFR-3 restated), 04 gained an implementation-status section (implemented / POC-simplified / not-started), 05 gained the implemented explain-only sequence (§3a) alongside the superseded §3, VectorStore in the class diagram, and updated composer/lifecycle notes.
- Ownership repointed: memory protocol v2 (this file), CLAUDE.md rules 1–4 + doc pointers, doc map now repo-paths-first with frozen Notion originals listed as historical.
- Prior in this same working session: Notion sync of the pivot (02/03/04/05) — now superseded by the migration itself.
**Decisions made:** Notion-retirement row (Decision Log).
**Artifacts created/updated:** `docs/*` (6 new files), `CLAUDE.md`, `MEMORY.md` (protocol v2). No Notion writes.
**Next session candidates:**
1. Git commit of the full working tree (Yash said he'll do it)
2. Golden Q&A set for the explain-only answer contract
3. Agent pipeline (5-stage DAG) on top of the SPI

## 2026-07-19 · Session 2 — Dual vector-store POC + explain-only pivot
**Session summary:**
- Built the `VectorStore` SPI with `PgVectorStore` and `MilvusVectorStore` (Milvus 2.6.20, Java SDK 2.6.22); `VECTORSTORE_MODE` env flips serving with zero code change. Postgres-first ingest + count reconciliation; startup backfill of an empty Milvus collection from Postgres; Milvus-down ⇒ FTS-only + `retrievalDegraded`. Compose profile `milvus` (single-container embedded etcd, `DEPLOY_MODE=STANDALONE` required).
- **Yash approved the explain-only pivot mid-plan**: gateway unwired from `AnswerService` (code kept), answers now stitch rule + dictionary + `ruleCardHistory` version narrative; `rule-history` citation type added; v2 sample workbook (threshold 25→30) demos "how a driver changed".
- Verified: 10 unit + 1 Milvus Testcontainers IT + 5 extractor tests green; `demo.sh` end-to-end identical in both modes; degradation and backfill exercised live. Fixed Docker 29 / Testcontainers incompatibility (`api.version=1.44` pin, Testcontainers 1.21.3).
**Decisions made:** explain-only pivot row (Decision Log).
**Artifacts created/updated:** `app/…/vectorstore/*` (new), `HybridRetriever`, `IngestionService`, `AnswerService`, `LlmClient`, `CatalogRepository`, `ApiControllers`/UI flag, `application.yml`, `docker-compose.yml` (+`docker/milvus/`), `pom.xml`, tests, `README.md`, `demo.sh`, `make_samples.py` (+v2 workbook), `.env.example`, `Makefile`, CLAUDE.md §Commands. No Notion writes.
**Next session candidates:**
1. Approve + apply Notion sync for the explain-only pivot (03/04/05 + M3 redefinition)
2. Golden Q&A set for the explain-only answer contract
3. Agent pipeline (5-stage DAG) on top of the SPI
4. git commit/push decision

# 5. Session Index (append-only, one line per rolled-out session)

- 2026-07-19 · Session 1 — Bootstrap: read Notion design pages, wrote slim `CLAUDE.md` + this `MEMORY.md` (protocol v1); flagged 04-title inconsistency (later moot).

# 6. Terminology (queue non-obvious terms here; owner for definitions)

- **Rule card** — reviewed, structured representation of one extracted calculation rule; only `approved` cards are retrieval-eligible.
- **Verified query** — parameterized SQL template with NL text + embedding; the only thing the gateway will execute.
- **Evidence (Approach B)** — immutable artifact reference (chunk / rule_card / lineage / schema + doc_version) exchanged between agents by ID, never as prose.
- **Stale** — approved artifact whose source doc version changed; excluded from answers until re-reviewed (stale rule cards DO feed the version-lineage narrative via `ruleCardHistory`, cited as `rule-history`).
- **Serving copy** — the vector store's copy of chunk embeddings (Milvus mode); Postgres is the system of record, the serving copy is count-reconciled per doc version and rebuildable via startup backfill.
- **Explain-only answer** — answer contract since 2026-07-19: rule + dictionary + version lineage with citations; never queries live data; numbers only from approved rule cards.

---
*Checkpoint template:* **Session summary / Decisions made / Artifacts created-updated / Next session candidates**
