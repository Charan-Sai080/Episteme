<div align="center">
  <h1>🏛️ Episteme</h1>
  <p><b>The AI Codebase Orchestration & Knowledge Graph Engine</b></p>
  <p>
    <img src="https://img.shields.io/badge/Java-21-blue.svg" alt="Java 21" />
    <img src="https://img.shields.io/badge/Storage-SQLite-003B57.svg" alt="SQLite" />
    <img src="https://img.shields.io/badge/Parser-Spoon-orange.svg" alt="Spoon" />
    <img src="https://img.shields.io/badge/License-PolyForm%20Noncommercial-red.svg" alt="License" />
  </p>
</div>

---

## 📖 Overview

Modern AI coding agents (like Claude, Cursor, and Copilot) suffer from "Context Window Exhaustion" and hallucination when dealing with massive enterprise codebases. They rely on reading flat text files or fuzzy vector searches (RAG), which often fail to understand deep architectural dependencies.

It is a deterministic static-analysis engine that parses Java repositories into a local SQLite knowledge graph. By extracting **Semantic Contracts** (signatures and annotations) and **Execution Traces** (calls and field reads/writes), Episteme aims to give AI agents a queryable map of the codebase.

## ✨ Key Features

* **Java AST indexing:** Uses Spoon in no-classpath mode with Java 17 source compliance.
* **Local graph storage:** Uses SQLite WAL and stores semantic contract fields with MessagePack. Changed source snapshots are published in one transaction.
* **Recursive graph traversal:** SQLite queries follow supported dependencies in both directions with cycle and depth checks.
* **Agent-facing API:** The loopback REST API exposes paginated summaries, contract details, and bounded graph traversal.
* **Deduplication:** Automatically deduplicates external standard libraries (`java.util.*`) via lightweight symbol stubbing.

## 🚀 Quick Start

### 1. Build the Engine
Requires Java 21 and Maven.
```bash
mvn -B clean verify
```
This generates the executable fat-jar in the `target/` directory.

### 2. Index a Repository
Build the `graph.db` Knowledge Base for any Java project.
```bash
java -jar target/episteme-engine-1.0.0-SNAPSHOT.jar index --project /path/to/your/java/project
```

### 3. Export the graph

```bash
java -jar target/episteme-engine-1.0.0-SNAPSHOT.jar export --db graph.db --out graph.json
```

### 4. Serve the local graph API

```bash
java -jar target/episteme-engine-1.0.0-SNAPSHOT.jar serve --db graph.db --port 8080
curl http://127.0.0.1:8080/api/health
curl 'http://127.0.0.1:8080/api/symbols/search?query=Example&limit=10'
```

Use `--port 0` to let the OS choose a port. The command prints the bound address and runs in the foreground until interrupted. It opens an existing graph read-only and listens only on loopback. Index a project before starting the server. You can use shell backgrounding or a service manager when the API should outlive the terminal session.

| Endpoint | Result |
| --- | --- |
| `GET /api/health` | Database health |
| `GET /api/packages?limit=10&offset=0` | Package names and total count |
| `GET /api/symbols/search?query=...&limit=10&offset=0` | Matching symbol summaries and total count |
| `GET /api/symbols/{id}` | Symbol, contract when available, and direct execution edges |
| `GET /api/symbols/{id}/downstream?maxDepth=3&limit=100` | Paths through calls and field reads/writes |
| `GET /api/symbols/{id}/upstream?maxDepth=3&limit=100` | Paths through callers and hierarchy relationships |

List limits are 1–100. Traversal limits are 1–500, with depth 1–10 and one shortest path per reachable symbol. See the [traversal milestone](docs/milestones/3.4-traversal-api.md) for path semantics.

### 5. Review Maven dependencies against local advisories

Export Maven's resolved dependency tree with the non-verbose JSON goal, then pass it to Episteme. Run the export in the appropriate module and profile context. Repeat `--tree` for multiple exports.

```bash
mvn -B org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree \
  -DoutputType=json -DoutputFile=dependency-tree.json
java -jar target/episteme-engine-1.0.0-SNAPSHOT.jar dependencies --tree dependency-tree.json
java -jar target/episteme-engine-1.0.0-SNAPSHOT.jar dependencies --tree dependency-tree.json \
  --advisories ./maven-osv --fail-on-match > dependency-report.json
```

`--advisories` accepts an OSV JSON record or a directory of JSON records. Extract a Maven advisory snapshot into that directory before use. Episteme reads both inputs locally and writes JSON to stdout. See the [Maven tree format](https://maven.apache.org/plugins/maven-dependency-plugin/examples/tree-mojo.html) and [OSV data downloads](https://google.github.io/osv.dev/data/).

The inventory excludes project roots and groups dependency occurrences by resolved Maven group, artifact, and version. Scopes are combined and `direct` is true if any supplied tree contains a direct occurrence. Matching uses exact versions and Maven ecosystem intervals. Repository-qualified Maven packages and other range types can produce coverage warnings. Findings depend on the supplied advisory snapshot. Empty findings can reflect missing or stale advisory data. The report evaluates dependency versions, while runtime impact requires separate evidence.

| Exit | Meaning |
| --- | --- |
| 0 | Report written. With `--fail-on-match`, no match or coverage warning was found in the supplied data. |
| 2 | Invalid command, invalid input, or report write failure. |
| 3 | Report written with matches and `--fail-on-match` enabled. |
| 4 | Report written with coverage warnings and no matches, with `--fail-on-match` enabled. |

CI can retain a separate report for every Maven reactor module together with build and advisory snapshot provenance. See the [CI reporting milestone](docs/milestones/phase-5-ci-dependency-reporting.md).

### 6. Index a Maven reactor with source evidence

Use `index --maven` on a trusted Maven checkout to resolve its per-module compile classpaths. Enable exact snippets with `serve --source-root <indexed-root>`. The API also provides paginated Java call-site facts and rule-based explanations at `/api/symbols/{id}/semantics`. See the [Maven source intelligence milestone](docs/milestones/phase-6-source-intelligence.md) for setup, limits, and examples.

## Project status and development

Episteme indexes one Java source tree per database. An unchanged scan skips parsing. A source change refreshes the graph in bounded Spoon batches while preserving surviving symbol IDs. Plain source-tree indexing uses Java 17 compliance and can miss inherited members across batches. Maven mode uses the selected build settings and classpaths. See the [project assessment](docs/project-status.md) and [milestone tracker](docs/progress.md).

In Claude Code, run `/milestone-loop <milestone ID or goal>` to plan, implement, and independently review each granular milestone. See the [workflow](.claude/skills/milestone-loop/SKILL.md).

## ⚖️ License

This project is licensed under the **PolyForm Noncommercial License 1.0.0**. 

You are free to read, modify, and use this software for learning, research, or personal projects. **Commercial use is strictly prohibited without a commercial license.** 

If you wish to use Episteme in a commercial product, production environment, or as part of a paid service, you must contact the author to acquire an Enterprise Commercial License. See `LICENSE` for exact details.
