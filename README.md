# Episteme

Episteme indexes Java source into a local SQLite graph for onboarding, code navigation, and change-impact analysis. Find a method, read its contract and exact source, then follow its callers or downstream relationships. The CLI and loopback REST API let developers and coding agents do that without loading the whole graph.

**[Download Episteme v1.1.0](https://github.com/Charan-Sai080/Episteme/releases/tag/v1.1.0)** · [Benchmarks](#benchmarks) · [Project status](docs/project-status.md)

## Quick start

Requires Java 21 to run. Maven is also required to build from source or use reactor-aware indexing.

1. Download [the shaded JAR](https://github.com/Charan-Sai080/Episteme/releases/download/v1.1.0/episteme-engine-1.1.0.jar) and optionally verify it with [SHA256SUMS](https://github.com/Charan-Sai080/Episteme/releases/download/v1.1.0/SHA256SUMS). To build instead, run `mvn -B clean verify` and use the JAR in `target/`.
2. Index a trusted Maven checkout, then start the local API.

~~~bash
java -jar episteme-engine-1.1.0.jar index --maven --project /path/to/reactor --db graph.db
java -jar episteme-engine-1.1.0.jar serve --db graph.db --source-root /path/to/reactor --port 8080
~~~

Maven mode uses the selected reactor's UTF-8 Java 8–21 application sources and compile classpaths. It runs Maven build plugins and recreates build output, so keep the JAR and graph database outside that output. For a plain source tree, omit `--maven` and point `--project` at the source directory. Plain mode uses Java 17 source compliance and skips unchanged inputs.

### Query the graph

~~~bash
curl 'http://127.0.0.1:8080/api/symbols/search?query=Example&limit=5'
curl 'http://127.0.0.1:8080/api/symbols/123/source?limit=800'
curl 'http://127.0.0.1:8080/api/symbols/123/semantics?limit=5'
curl 'http://127.0.0.1:8080/api/symbols/123/upstream?maxDepth=3&limit=12'
~~~

Replace `123` with an ID from search. The server opens an existing graph read-only and binds to loopback. Use `--port 0` for an available port.

| Endpoint | What it returns |
| --- | --- |
| `GET /api/health` | Database health |
| `GET /api/packages` | A package page and total count |
| `GET /api/symbols/search?query=…` | A symbol page and total count |
| `GET /api/symbols/{id}` | The symbol, available contract, and direct execution edges |
| `GET /api/symbols/{id}/source` | Verified source text from the indexed file. Requires `--source-root`. |
| `GET /api/symbols/{id}/semantics` | Call-site facts and rules for overload selection, dispatch, and method references |
| `GET /api/symbols/{id}/upstream` or `/downstream` | Bounded paths through supported graph relationships |

Source excerpts default to 1,200 Unicode code points and support paging. Semantics defaults to five sites with one explanation per rule on the page. Traversal returns one shortest path per reached symbol. Call sites and method references describe static analysis evidence. Framework wiring, reflection, and the receiver selected during an actual execution can require additional evidence. See the [Java source intelligence milestone](docs/milestones/phase-6-source-intelligence.md).

To export the graph:

~~~bash
java -jar episteme-engine-1.1.0.jar export --db graph.db --out graph.json
~~~

### Review Maven dependencies

Generate the resolved tree in the desired Maven module and profile. Repeat `--tree` to add more trees.

~~~bash
mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree \
  -DoutputType=json -DoutputFile=dependency-tree.json
java -jar episteme-engine-1.1.0.jar dependencies --tree dependency-tree.json
java -jar episteme-engine-1.1.0.jar dependencies --tree dependency-tree.json \
  --advisories ./maven-osv --fail-on-match > dependency-report.json
~~~

The command matches resolved Maven versions against supplied OSV JSON records. `--fail-on-match` returns 3 for matches and 4 when coverage is incomplete and no matches were found. A dependency match is version evidence. GitHub Actions can retain one report per module with the build revision and snapshot provenance. See the [dependency audit](docs/milestones/phase-4-delivery.md), [CI reporting](docs/milestones/phase-5-ci-dependency-reporting.md), and [official OSV data downloads](https://google.github.io/osv.dev/data/).

## Benchmarks

Both comparisons gave the same model, `gpt-6.3-astra` at medium reasoning effort, the same task in separate clean checkouts. Both arms had repository and Maven tools. The assisted arm also had the Episteme API. Each condition ran once per task. Onboarding was scored against source, and both patches received the same held-out tests after the agent runs.

### Commons Statistics 1.2 · Maven reactor

**Onboarding:** Trace the exact binomial test from inference to distribution, including tail probabilities, dispatch, and the search callback. **Code change:** Add a cross-module opt-in mid-p policy while preserving exact defaults, numerical stability, and validation.

| Task | Condition | Accuracy | Time | Input tokens | Cached input | Output tokens |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Onboarding | Local tools | 10/10 | 59.96 s | 90,295 | 77,936 | 1,812 |
| Onboarding | Local tools + Episteme | 10/10 | 52.15 s | 56,960 | 46,038 | 1,708 |
| Code change | Local tools | 8/8 held-out | 131.74 s | 267,189 | 251,387 | 3,399 |
| Code change | Local tools + Episteme | 8/8 held-out | 114.71 s | 262,574 | 245,811 | 4,204 |

The five application modules produced **135 indexed source files**, 2,591 symbols, and 5,977 typed edges. The index build took **15.63 seconds** and is excluded from agent timing. Both patches passed the eight identical held-out tests. Full verification recorded **48,491** and **48,493** passes, respectively, with **48 skips each** and no failures. The assisted patch added two more agent-authored tests.

The assisted onboarding run used **37% fewer total input tokens** at equal accuracy. The coding run was faster and used slightly fewer total input tokens, while uncached input and output increased. The pairs ran on separate days. The agent used search and traversal, and the effect of snippets and semantics was not isolated.

[Full reactor benchmark, scoring, and limitations](docs/benchmarks/commons-statistics-reactor.md) · [Download reactor evidence](docs/benchmarks/evidence/commons-statistics-evidence.zip)

### Commons CSV 1.14.1 · Smaller project

**Onboarding:** Explain how a CSV string becomes named field values. **Code change:** Add a bounded record read without advancing on zero or negative input or losing a prefetched record.

| Task | Condition | Accuracy | Time | Input tokens | Cached input | Output tokens |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Onboarding | Local tools | 8/8 | 41.84 s | 84,620 | 74,467 | 1,451 |
| Onboarding | Local tools + Episteme | 8/8 | 50.14 s | 90,381 | 80,393 | 1,786 |
| Code change | Local tools | 6/6 held-out | 60.47 s | 88,344 | 81,016 | 1,601 |
| Code change | Local tools + Episteme | 6/6 held-out | 64.01 s | 127,151 | 119,228 | 1,967 |

This pilot used **12 production Java files**. Assisted runs took longer and used more input tokens at equal accuracy. Both patches passed **922 tests**, with **11 skips** and no failures. The graph did not reach the iterator callback from `getRecords()`. Both agents found it in the source.

[Full pilot, scoring, and the missing graph path](docs/benchmarks/commons-csv-pilot.md) · [Download pilot evidence](docs/benchmarks/evidence/commons-csv-pilot-evidence.zip)

Input totals include cached input over multiple model calls. They are cumulative usage measurements. Neither benchmark measured peak context occupancy or billed cost. Smaller-model performance remains unmeasured. The evidence archives include prompts, run metrics, final answers, patches, and grading materials.

## Development and license

Run `mvn -B clean verify` on Java 21, and `python3 -B -m unittest discover -s tests/ci` for the CI reporting scripts. See the [milestone tracker](docs/progress.md) and [contribution workflow](.claude/skills/milestone-loop/SKILL.md).

Episteme is licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE).
