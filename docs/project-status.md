# Episteme Project Status

Episteme indexes a Java source tree into a local SQLite graph for code navigation and impact analysis. The CLI supports indexing, JSON export, and a loopback REST API. The REST API supplies paginated package and symbol summaries, decoded contracts, source excerpts, Java call-site facts, and bounded upstream and downstream paths.

## What is implemented

| Area | Current behavior |
| --- | --- |
| Build | Maven targets Java 21 with pinned build plugins, committed JUnit fixtures, and a runnable shaded JAR. |
| Ingestion | Plain source-tree mode hashes files and skips unchanged parsing. Maven mode resolves application classpaths per reactor module and refreshes using the selected build. Changes publish one transaction and preserve IDs for surviving symbols. |
| Storage | SQLite WAL, package and source ownership, MessagePack contracts, and unique typed graph edges. The next indexing run refreshes legacy graph snapshots using the new schema. |
| Query | Paginated package and symbol summaries, contract detail and direct execution edges, and bounded traversal over the indexed graph. Legacy symbols may lack source ownership or a contract until reindexed. |
| Delivery | The shaded CLI includes `index`, `export`, and `serve`. `serve` opens an existing graph read-only and listens on loopback. |

## Verification and limits

The pre-Phase 3 commit could not parse its Maven POM, and the prior packaged indexer emitted duplicate edges, lacked contract rows, and retained graph data after source deletion. The Java 21 baseline and snapshot changes have regression coverage for those cases. Independent milestone reviews additionally exercised cross-file overloads, graph migration, transaction rollback, symlinked project roots, pagination, legacy records, and traversal cycles.

Plain mode uses Java 17 source compliance without the project classpath and can miss relationships across AST batches. Maven mode uses one application model per selected module and the resolved classpath for UTF-8 Java 8–21 source. An API path represents static graph evidence. Java semantics distinguishes a selected declaration, the invocation rule, and unresolved references. Exact excerpts require the operator to opt in to the indexed source root. The earlier local release ZIP and Gson benchmark predate this delivery and are outside this verification.

## Defensive dependency auditing

The `dependencies` command imports resolved Maven JSON trees and can match exact versions and Maven ecosystem ranges against local OSV records. It reports direct and transitive dependency occurrences at the resolved Maven coordinate level. Advisory matches depend on the supplied snapshot and do not establish runtime exposure. See the [Phase 4 delivery plan](milestones/phase-4-delivery.md).

GitHub Actions can retain one dependency report per Maven reactor project with Git, toolchain, and advisory snapshot provenance. See the [CI reporting milestone](milestones/phase-5-ci-dependency-reporting.md).

## Next delivery decisions

- Evaluate the REST API on representative Java repositories and measure whether pagination and drill-downs reduce the context agents need.
- Prioritize an MCP adapter once the REST contract has been exercised. Choose the order of contract-first validation, local visualization, and CI integration from that evidence.
- Improve source discovery and classpath-aware resolution where the current static model misses important edges. Benchmark larger snapshots and upgrade parser coverage against representative Java source versions.

See [milestone progress](progress.md) and the [delivery queue](milestones/README.md).
