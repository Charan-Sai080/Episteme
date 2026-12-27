# Phase 5 — CI dependency reporting

Package the defensive dependency report as a CI artifact per Maven reactor module. Each report identifies the build and advisory snapshot it used. A policy match, incomplete coverage, stale advisory data, and invalid input have distinct outcomes.

## Delivery plan

| Unit | Work | Acceptance |
| --- | --- | --- |
| 5.1 | Maven reactor capture | Export one resolved tree per selected module, including modules without dependencies. Use repository-relative paths to distinguish projects. Check nested modules and an intra-reactor dependency. |
| 5.2 | OSV snapshot acquisition | Validate the official Maven OSV archive or a supplied local archive. Record its source, publication date and date source, retrieval time, record count, and SHA-256. Reject invalid inputs and detect stale snapshots. |
| 5.3 | Reporting and GitHub Actions | Join module output and provenance, retain available reports on failure, and verify separate policy and data statuses. Run the Java 21 and packaged integration checks. |

The Maven and OSV implementations can proceed in parallel against their capture interfaces. The report joins them and calls the Phase 4 CLI. Each unit and the full pipeline have an independent review gate.

- [x] 5.1 Maven reactor review
- [x] 5.2 advisory snapshot review
- [x] 5.3 CI integration review

## Running locally

Use Python 3.11 or later, Java 21, and Maven. Run from a Git checkout of the reactor root. The default Maven reactor is selected, including active profile modules. Use a new report directory.

```bash
python3 -B scripts/ci/dependency_report.py --build \
  --jar target/episteme-engine-1.0.0-SNAPSHOT.jar --output /tmp/episteme-report
```

Omit `--build` to use a prebuilt scanner JAR. Module collection still invokes Maven package with tests skipped so Maven can resolve reactor artifacts. To use a local snapshot, supply `--archive maven-osv.zip --published-at <ISO-8601-UTC>`. For the official OSV export, the HTTP Last-Modified timestamp is recorded as the publication indicator. A local snapshot uses the publication time supplied by the caller. The default maximum age is 72 hours.

The artifact contains `manifest.json`, original Maven trees in `trees/`, and one Phase 4 scanner report per successfully read module in `reports/`. The manifest records the Git revision, reactor path, dirty state, Java and Maven versions, and scanner JAR hash. Every module maps to its tree, tree hash, report filename, status, and counts when available. Build provenance records whether Maven verification was requested and completed in the report run. The scanner hash identifies the JAR actually used, including when a prebuilt JAR is supplied.

| Exit | Outcome |
| --- | --- |
| 0 | Fresh snapshot and no matching advisories or coverage warnings in the supplied records. |
| 2 | Invalid input, build, snapshot, module report, or output. The operation retains any usable output. |
| 3 | Fresh, complete report with one or more version matches. |
| 4 | Fresh snapshot with unsupported advisory coverage. The reports can also contain known matches. |
| 5 | Stale snapshot. Module inventories are retained and policy is unevaluated. |

GitHub Actions retains the artifact for 14 days and distinguishes each outcome in the workflow summary. Matches warn by default. Manual runs can enable `enforce_matches` to fail the job on a complete report with matches. Data and reporting failures fail the job after artifact upload.

## Review record

The independent reviewer gave all three units and the cumulative milestone a GREEN FLAG. Java 21 verification passed 50 Java tests and 17 Python tests. The reviewer checked all five outcomes with an actual five-project reactor, verified retained reports and digests, and validated the workflow and its policy gate locally. A separate packaged run processed the official Maven OSV archive against Episteme's actual resolved tree.

## Proposed next milestone — Interactive website

Build a local graph explorer on the packaged Phase 3 API. Deliver an application shell with paginated package and symbol search, a symbol detail view, and an interactive upstream or downstream path graph. Add keyboard navigation, clear loading and data-limit states, and a browser smoke test against the shaded JAR. Show graph paths as static-analysis results and keep the initial site runnable without third-party runtime assets.
