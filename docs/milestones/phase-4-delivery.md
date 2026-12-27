# Phase 4 — Defensive dependency inventory and advisory matching

Phase 4 provides a local report that teams can use to review resolved Maven dependencies against advisory data they already have. A dependency match establishes that a supplied advisory describes the package version in the supplied dependency tree. Application-level reachability, package deployment, and remediation status require separate evidence.

## Parallel delivery plan

| Unit | Owner and boundary | Acceptance |
| --- | --- | --- |
| 4.1 Inventory | Maven tree reader and its tests | Read Maven JSON dependency trees, exclude project roots, retain direct/transitive scope evidence, deduplicate resolved coordinates, preserve different versions, and reject invalid input. |
| 4.2 Advisory matching | OSV matcher and its tests | Match exact Maven package names with explicit versions or Maven ecosystem ranges, handle boundary events and withdrawn advisories, and surface incomplete coverage. |
| 4.3 CLI integration | Picocli command, command tests, and documentation | Combine both modules via their shared coordinate record. Output deterministic JSON from local inputs. Check malformed input and exit statuses. Verify the result in the shaded JAR and preserve Phase 3 behavior. |

Units 4.1 and 4.2 share only the coordinate record and can proceed concurrently. The CLI can be implemented against those interfaces while both are in review. There is an independent review gate for each unit and a cumulative gate for the complete delivery.

- [x] 4.1 inventory review
- [x] 4.2 advisory matching review
- [x] 4.3 CLI review
- [x] Java 21 clean checkout and shaded-JAR integration review

## Review and verification

The independent reviewer gave the inventory, matcher, CLI, and cumulative Phase 4 a GREEN FLAG. Equal Maven version boundaries now preserve the advisory's order, and the CLI reports a closed output pipe as an I/O failure. Both issues have regression coverage and were independently rechecked in the packaged JAR.

Java 21 clean verification passed all 50 tests. The packaged command processed a real Maven export with 52 unique dependency coordinates and a public Maven OSV snapshot containing 7,427 records. Phase 3 packaged indexing, export, REST queries, and shutdown checks also passed.

## Follow-on milestone

[Phase 5 CI dependency reporting](phase-5-ci-dependency-reporting.md) packages the dependency command as per-module reports with build and advisory provenance.
