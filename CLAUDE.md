# CLAUDE.md — driver-insights

AI-powered insights platform: plain-English questions about business metrics/entities, answered by joining (1) business definitions (Confluence/docs), (2) calculation logic (SQL in Excel tabs), (3) live data (SQL Server / Postgres / Hadoop) — with document-versioned provenance on every answer. First domain: **driver calculations** ("why is product X heavy?"); users are system admins.

## Memory protocol (do this first)

1. **First action every session** (except messages prefixed `quick:`): read `MEMORY.md` at repo root and follow its Protocol block exactly. Standing Context there = synced cache; owner sources are canonical and win conflicts. Never ask Yash to re-explain the project.
2. **If `MEMORY.md` is missing or unreadable: say so immediately and stop.** Never proceed on remembered or assumed project context.
3. Ownership: **repo `docs/*` (requirements/plan/HLD/LLD) = design canon · repo code + README = implementation reality · `MEMORY.md` = session memory + decision state.** Notion retired 2026-07-19 — pages frozen, historical only, never treat them as current. The doc map lives in `MEMORY.md`.
4. `quick:` messages: throwaway questions only — no design edits, no memory writes, no `docs/*` writes under `quick:`.

## Working rules (non-negotiable)

1. **No side-effectful actions without explicit approval** — git pushes, deletions, external API writes. State the plan, wait. "Have you included X?" is a question, not an instruction to act. **Sole standing exception:** the `MEMORY.md` WIP-uncommitted append defined in its Protocol block (loss insurance) is pre-approved.
2. **Design changes**: propose in chat → Yash approves → implement → update the matching `docs/*` page in the same change → record in `MEMORY.md` Decision Log at commit.
3. **Challenge design choices freely**; propose alternatives with trade-offs; name failure modes before answering. Brainstorming stage — nothing is sacred except the invariants below.
4. **Verify before asserting** anything version/price/API-status dependent (Milvus, Spring AI, pgvector, Azure model availability). Training knowledge may be stale. Market/competitive claims: search who already built this or adjacent, extract gaps and strengths, cite sources + dates, separate fact from opinion.
5. Ambiguous or high-stakes → ask first. Clear-cut → just do it. Direct, concise; skip basics.

## Product invariants (violating these is a bug, not a style choice)

- **Zero hallucinated numbers.** Every numeric claim comes from an executed query result set; the composer copies numbers verbatim, never computes. Unmapped claims → `ANSWER_UNGROUNDED` → one retry → refuse loudly.
- **Verified/templated queries only** against the data layer. No free-form NL2SQL, ever. Future flexibility = constrained intermediate representation compiled deterministically to SQL.
- **Read-only gateway is the only path to live data**, enforced three ways: read-only DB accounts, `Connection.setReadOnly(true)`, statement-type check (SELECT/WITH only). 30s timeout, 500-row cap, schema allow-list from `SchemaBinding`.
- **Deterministic, auditable ingestion**: manifest-driven, manual trigger, SHA-256 hash-gated, full `document_version` lineage. Approved rule cards go **stale** on source-doc change and leave retrieval until re-reviewed — correctness beats availability.
- **One-way dependency `modules/*` → `core`**, ArchUnit-enforced in CI. New domain = new module directory, zero core edits.
- **Every answer carries provenance**: doc version, rule card, query ID, rows, correlation ID → `answer_audit`.

## Where things live

- Architecture decision state, stack, repo layout, error taxonomy, config, milestones, current status → `MEMORY.md` (Standing Context + Decision Log).
- Full design detail → repo `docs/` (design canon; migrated from Notion 2026-07-19, index at `docs/README.md`).
- POC→production gaps → repo `README.md`. Read it before assuming any target-layout component exists.

## Commands

- `make run` — pgvector-mode stack (db + extractor + app) via docker compose; UI at `localhost:8080`
- `make run-milvus` — same stack served by Milvus (`VECTORSTORE_MODE=milvus`, compose profile `milvus`)
- `make demo` — end-to-end curl walkthrough incl. the v2 rule-change narrative (stack must be running)
- `make test` — extractor pytest suite · Java units: `cd app && mvn test`
- `make test-milvus` — Java tests + Milvus Testcontainers IT (`mvn test -Pmilvus-it`, needs Docker)
- `make clean` — tear down compose stack + volumes (incl. milvus profile)
- Regenerate samples: `python3 scripts/make_samples.py` (needs `openpyxl`)
