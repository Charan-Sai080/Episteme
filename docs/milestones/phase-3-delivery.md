# Phase 3 delivery plan

Establish the Java 21 build baseline, deliver 3.2 through 3.5 in order, and verify the packaged CLI and REST API together. The API binds to loopback by default. Verification uses fresh temporary SQLite files and the packaged JAR.

- [x] **Java 21 baseline.** Reviewer GREEN FLAG for the staged baseline. A clean clone of `9dfdee6` passed `mvn -B clean verify` on Java 21.0.13.1 with 14 tests. The packaged CLI indexed and exported the sample fixture.
- [x] 3.2.1: Javalin lifecycle with 127.0.0.1, ephemeral port support, deterministic startup/teardown and externally managed DB dependency. A startup failure must release its connector and allow a new server to bind.
- [x] 3.2.2: GET /api/health uses a real SQLite read, HTTP 200 UP versus 503 DOWN, Jackson JSON. Test health and DB unavailability on ephemeral ports. Verify the scaffold through integration.
- [x] 3.3.1: Persist package, file ownership, symbols and method/constructor contract payloads. Combine with atomic refresh foundation required by 3.4. Use one transaction for writes and hashes, retain stable IDs for surviving FQNs, rebuild legacy unowned snapshots on next index, handle removals and retries. Whole-graph refresh when source hashes change is acceptable if documented, with unchanged scans skipped. Keep bounded Spoon batches. Preserve prior graph on any failed reindex. Remove duplicate extraction and persist unique typed edges. Cover overloads, cross-file declarations and fields.
- [x] 3.3.2: Read DAO and API for packages and symbol search/detail. Prepared parameters, stable pagination and total_count, literal matching, DTOs rather than BLOBs, nullable contracts for stubs/old DB, errors for invalid IDs and missing IDs. Exercise via actual indexed temp fixture.
- [x] 3.4.1: Bounded upstream/downstream traversal with path_from_root, deterministic result order, cycle protection, path semantics and selected edge types. Validate depth/result limits and preserve existing Java DAO callers. Exercise graph fan-out, diamond, cycle and missing root.
- [x] 3.5.1: Wire existing serve CLI to actual server, preserve --db/-d and --port/-p, validate DB and port, show actual ephemeral port, keep foreground lifecycle with shutdown hook and reliable nonzero failure. Validate packaged process, normal shutdown and rejected starts. Foreground provides standard shell/service-manager backgrounding.

## Design decisions to verify

- Index snapshots belong to one project root per database. Reuse stable symbol IDs for unchanged identities. A refresh must publish either the prior graph or the completed replacement, including hashes.
- Package and symbol summaries use an ordered page and `total_count`. Literal text search treats SQL wildcard characters as data. Symbol detail can represent legacy rows and external stubs without fabricated contract content.
- Each traversal response can retain one deterministic shortest path per reachable symbol. The root belongs to each path, and cycles do not reintroduce it as a result. Bound depth and result work at the API and report truncation if applicable.
- The server binds to loopback and reads the same SQLite graph written by indexing. Its CLI process owns the server and database pool. Use the normal shell or a service manager to background that foreground command.


## Verification record

The reviewer approved the baseline and each implementation and milestone integration through 3.5. The two blocking findings were addressed and re-reviewed. Indexing an explicitly symlinked project root now retains the graph, and serving a database with an incomplete API schema fails before binding. The packaged API opens current and legacy graphs read-only, and the Java 21 suite covers both graph storage and HTTP behavior.

**Phase 3 integration GREEN FLAG.** The independent clean Java 21 verification passed all 33 tests. The shaded JAR indexed and exported a fixture, served each REST route, and shut down the HTTP connector and database pool. The reviewer also verified legacy data, both startup and indexing fixes, and consistent graph reads during a concurrent reindex.
