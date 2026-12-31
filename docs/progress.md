# Episteme Progress Tracker

Episteme indexes Java source into SQLite and exposes the graph through JSON export and a local REST API. The Phase 3 delivery covers the embedded server, paginated symbol queries, contract details, bounded graph traversal, and the packaged server command.

See the [project assessment](project-status.md) for capabilities and limits and the [Phase 3 delivery plan](milestones/phase-3-delivery.md) for verification. New milestone completion requires granular and integration approval through the [milestone loop](../.claude/skills/milestone-loop/SKILL.md).

## Phase 1 — Ingestion and storage

- [x] 1.1 Database schema and storage
- [x] 1.2 Spoon environment and file hashing
- [x] 1.3 AST extraction baseline
- [x] 1.4 CLI wiring for indexing
- [x] 1.5 Trace extraction and batching baseline
- [x] Package, source ownership, and semantic contract persistence (delivered in 3.3.1).

## Phase 2 — Graph resolution and querying

- [x] 2.1 Inter-file symbol resolution baseline
- [x] 2.2 Graph edge construction baseline
- [x] [2.3 Recursive CTE traversal](milestones/2.3-recursive-queries.md)
- [x] Duplicate edge and stale graph cleanup (delivered in 3.3.1).

## Phase 3 — Export and REST API

- [x] [3.1 JSON graph export](milestones/3.1-json-export.md)
- [x] [3.2 Embedded API server scaffold](milestones/3.2-embedded-server.md)
- [x] [3.3 Progressive-disclosure endpoints](milestones/3.3-progressive-api.md)
- [x] [3.4 Upstream and downstream traversal endpoints](milestones/3.4-traversal-api.md)
- [x] [3.5 CLI server lifecycle](milestones/3.5-cli-serve.md)

## Phase 4 — Defensive dependency auditing

- [x] 4.1 Import resolved Maven dependency inventory
- [x] 4.2 Match the inventory to local OSV advisory records
- [x] 4.3 Integrate the CLI and verify the packaged workflow

See the [Phase 4 delivery plan](milestones/phase-4-delivery.md) for the implementation and review gates.

## Phase 5 — CI dependency reporting

- [x] 5.1 Capture the resolved Maven reactor by module.
- [x] 5.2 Record and validate the advisory snapshot.
- [x] 5.3 Retain per-module reports and enforce CI outcome handling.

See the [CI reporting milestone](milestones/phase-5-ci-dependency-reporting.md).

## Phase 6 — Maven-aware Java source intelligence

- [x] 6.1 Resolve application classpaths and inherited relationships in Maven reactors.
- [x] 6.2 Return exact revision-checked source excerpts.
- [x] 6.3 Expose Java call-site facts and deterministic explanations.
- [x] 6.4 Complete the larger repository benchmark.

See the [source intelligence milestone](milestones/phase-6-source-intelligence.md).

## Benchmark and roadmap

The [Apache Commons CSV pilot](benchmarks/commons-csv-pilot.md) compares the same model on onboarding and a code change with and without Episteme. The [source-backed Java intelligence roadmap](milestones/source-backed-agent-roadmap.md) prioritizes classpath resolution, source ranges, and verifiable Java semantics before an agent interface or interactive website.
