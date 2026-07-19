# 01 · Base Idea & Requirements

> **Update 2026-07-19 — explain-only pivot approved (Yash).** Live-data querying is
> removed from the answer path. Superseded below: the data-grounded leg of FR-1, the
> live-table-values leg of FR-2, FR-5 (row-level explanations), the "executed query"
> wording of NFR-3, and the example answer's live weight value. Current contract:
> answers explain how a driver is calculated and how it changed across document
> versions (rule + dictionary + version lineage); the only numbers permitted are those
> frozen in approved rule cards. NFR-3 restated: **zero hallucinated numbers — every
> numeric claim appears verbatim in an approved rule card.** Decision record:
> [03 · HLD](03-hld.md).

## Problem

Business-driver knowledge is split across three places: **Confluence/docs**
(definitions), **Excel sheets** (calculation SQL handed to system admins), and
**SQL/Hadoop tables** (live values). System admins cannot read SQL, so they can't
answer *why* a driver is classified the way it is (e.g., what makes a product
"heavy"). The platform answers these questions in plain English, with evidence.

**Example target answer (pre-pivot, kept for context):** *"Product X is classified
heavy because it weighs 32 kg; rule from query Q-17 (Driver Dictionary v7) classifies
anything over 25 kg as heavy."*
**Example target answer (explain-only):** *"'weight_class' is derived from weight_kg:
anything over 25 kg is classified heavy (Driver Dictionary v7, query Q-17). This rule
changed in v7: previously the threshold was 20 kg (v6)."*

## Functional requirements

- **FR-1** — Natural-language query via UI; two question classes: *semantic* ("what
  makes a driver heavy?") and *data-grounded* ("why is product X heavy?") —
  *data-grounded class superseded 2026-07-19; both now answered explain-only*
- **FR-2** — Answers synthesized from three source types: dictionary (Confluence/docs),
  calculation logic (SQL in Excel tabs), live table values (SQL/Hadoop) — *live-values
  leg superseded 2026-07-19; replaced by rule version history*
- **FR-3** — Every answer carries provenance: doc version, rule card, (pre-pivot: query,
  table rows)
- **FR-4** — Manifest-driven, **manually triggered** ingestion (no scheduled sync);
  Confluence via API, docs and Excel pushed via API; Excel tab selection per module
- **FR-5** — Row-level explanations joining rule + live value — *superseded 2026-07-19*
- **FR-6** — Module SPI: adding a new domain = a new directory of implementations under
  `modules/`, zero core/UI changes
- **FR-7** — Content-hash change detection: only changed documents re-processed; all
  derived artifacts versioned and tagged to the exact document version

## Non-functional requirements

- **NFR-1** — Internal tool: ~50–200 admins, <10 concurrent; latency <3 s (dictionary
  answers), 5–15 s (data-grounded — target now applies to agent-pipeline answers)
- **NFR-2** — 99.5% availability during business hours
- **NFR-3** — **Zero hallucinated numbers**: every numeric/classification claim
  originates from an executed query, never LLM arithmetic — *restated 2026-07-19:
  every numeric claim appears verbatim in an approved rule card*
- **NFR-4** — Full audit trail: question → retrieval → evidence → answer, with
  correlation IDs
- **NFR-5** — Read-only, least-privilege data-layer access; schema allow-list —
  *retained for the unwired gateway code; no data-layer access in the answer path*

## Assumptions

- Managed LLM inside cloud tenancy (Azure OpenAI / Claude via Azure AI Foundry) is
  permitted
- Hadoop reachable via HiveServer2 / Spark Thrift JDBC
- Excel SQL is roughly current; seeds the verified-query library
- English only

## Key risks

1. **Docs-vs-reality drift** — Excel/Confluence logic may not match live jobs;
   mitigated by validation harness spot-checking extracted rules against live data
   (validation runs remain legitimate data-layer use — the pivot removed live data
   from *answers*, not from offline validation)
2. **Free-form NL2SQL correctness trap** — admins can't review SQL; mitigated by
   verified-queries-only policy at launch (moot in the answer path post-pivot; still
   binding if live grounding is ever re-approved)
3. **SQL → English rule extraction** is the hard part — AST parsing + LLM explanation
   + mandatory human review, never LLM alone
4. **Module abstraction done wrong = rewrite per module** — the Module SPI contract is
   the critical design decision; enforced one-directional dependency (modules → core)
   via ArchUnit in CI
