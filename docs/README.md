# Driver Insights — Design Docs

AI-powered data insights platform: lets non-technical system admins ask plain-English
questions about business drivers (e.g., *why is product X classified as heavy?*) and get
grounded, cited answers that join the driver dictionary (Confluence/docs), the
calculation SQL (Excel), and — since the explain-only decision — the rule's version
history instead of live data.

> **These files are the design canon.** Migrated from Notion on 2026-07-19; the Notion
> pages are frozen and no longer maintained. Ownership model: `docs/*` = design canon ·
> repo code + root `README.md` = implementation reality · `MEMORY.md` = decision state
> and session memory.

**Status (2026-07-19):**
- Approach B selected (2026-07-18): Milvus vector serving + bounded 5-stage agent
  orchestration; Approach A (pgvector) retained as fallback below ~5M vectors.
- **Explain-only pivot approved (2026-07-19):** no live-data queries in answers; the
  query gateway is out of the answer path (code kept, unwired, for cheap revert).
- POC implements dual vector serving behind the `VectorStore` SPI
  (`VECTORSTORE_MODE=pgvector|milvus`) and explain-only answers with version lineage —
  verified end-to-end in both modes. Agent pipeline not started.
- LLD skeleton approved (05 records the approval; the old Notion 04 title saying
  "pending approval" was stale).

**Design principles**

- Semantic catalog as source of truth; RAG for unstructured context; deterministic,
  reviewed rule extraction — never LLM-alone
- Zero hallucinated numbers — every numeric claim comes verbatim from an approved rule
  card (pre-pivot: from an executed query result)
- Manifest-driven, manually triggered ingestion with content-hash change detection and
  full doc-version lineage
- Module SPI: core is generic; each module (drivers, future domains) is a directory of
  implementations

**Contents**

| Doc | Scope |
|---|---|
| [01 · Base Idea & Requirements](01-requirements.md) | Problem, FR/NFR set, assumptions, key risks |
| [02 · Action Plan & Milestones](02-action-plan.md) | Approach, components, M1–M5, standards-review additions, out of scope |
| [03 · HLD & Tech Stack](03-hld.md) | Architecture, flows, stack rationale, Approach A/B decision record |
| [04 · LLD Skeleton](04-lld-skeleton.md) | Repo tree, data model, API surface, contracts, error taxonomy, A/B deltas |
| [05 · LLD — Detailed Design & Diagrams](05-lld-detailed.md) | Class/ER/sequence diagrams, lifecycles, algorithms, Approach B addendum |
