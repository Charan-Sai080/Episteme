# Episteme Milestone Queue

The [progress tracker](../progress.md) records milestone status. The [project assessment](../project-status.md) explains the current baseline and dependencies.

Run `/milestone-loop <milestone ID or goal>` in Claude Code to start an authorized milestone. The task manager records granular units and their acceptance criteria in the corresponding milestone document. A unit advances only after independent review of its implementation. A milestone advances after integration review.

| Order | Delivered work | Verification |
| --- | --- | --- |
| 1 | Establish a reproducible build baseline | Build and sample index/export from a clean Java 21 checkout. |
| 2 | [3.2 Embedded API server scaffold](3.2-embedded-server.md) | Verify startup, database health, error behavior, and teardown. |
| 3 | [3.3 Progressive-disclosure endpoints](3.3-progressive-api.md) | Verify real package and file ownership, paging, decoded contracts, and legacy reads. |
| 4 | [3.4 Traversal endpoints](3.4-traversal-api.md) | Verify unique and current edges, bounded paths, cycles, and convergence. |
| 5 | [3.5 CLI server lifecycle](3.5-cli-serve.md) | Verify the packaged command, read-only startup, and shutdown. |

See the [Phase 3 delivery plan](phase-3-delivery.md) for granular acceptance criteria and review evidence.
