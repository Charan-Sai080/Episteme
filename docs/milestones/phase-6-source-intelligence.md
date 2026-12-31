# Phase 6 — Maven-aware Java source intelligence

Episteme can use the selected Maven reactor at indexing time and return bounded, revision-checked source snippets and Java call-site facts. The milestone keeps the existing language-neutral agent surface and plain source-tree workflow.

## Delivery and review

| Unit | Delivery | Evidence |
| --- | --- | --- |
| 6.1 Maven build context | Opt-in Maven indexing resolves per-module source roots, compile classpaths, and compiler settings. Inheritance lookup examines intermediate classes and interfaces and filters declarations that cannot be overridden. | A real two-module reactor covers inherited fields and methods, a generic superclass, an active profile, custom source roots, Java 21 input, and rollback. |
| 6.2 Exact source excerpts | Store declaration spans and canonical source paths. Verify a file against its indexed SHA-256 before returning an exact excerpt. | Read-only legacy data, CRLF, Unicode, pagination, changed files, and symlink replacement were tested. |
| 6.3 Java call semantics | Persist source position, compile-time declaration or unresolved reference, receiver type, invocation kind, and method-reference creation. Explain each rule deterministically through the API. | Verify overload selection, virtual dispatch through a class or interface, explicit super calls, private calls, same-start nested expressions, and legacy snapshots. |
| 6.4 Benchmark | Compare an identical model on repository onboarding and a two-module feature, with and without Episteme. | See the [Commons Statistics benchmark](../benchmarks/commons-statistics-reactor.md). |

The Maven and source workstreams ran in parallel. The independent reviewer approved all three engineering units and the integrated candidate after Java 21 clean verification passed 58 tests. The larger reactor exposed a type-parameter issue, which now has direct regression coverage. The reviewer also gave the cumulative milestone a GREEN FLAG after independently replaying both benchmark patches and confirming the eight held-out checks, onboarding rubric, and usage records.

## Usage

Build the shaded CLI with Java 21 and Maven. Run Maven mode against a trusted checkout. It runs Maven effective-POM and clean/package goals, so normal project build plugins execute and the build output is rebuilt. Keep the scanner JAR and graph database outside the reactor's build output.

~~~bash
java -jar /path/to/episteme.jar index --maven --project /path/to/reactor --db /path/to/graph.db
java -jar /path/to/episteme.jar serve --db /path/to/graph.db --source-root /path/to/reactor
curl 'http://127.0.0.1:8080/api/symbols/search?query=methodName&limit=5'
curl 'http://127.0.0.1:8080/api/symbols/123/source?limit=800'
curl 'http://127.0.0.1:8080/api/symbols/123/semantics?limit=5'
~~~

Use the actual symbol ID returned by search. Maven mode currently indexes UTF-8 Java 8–21 application sources, one full AST model per selected module, and refreshes on every run to reflect the build context. The original source-tree mode remains available. Distinct declarations with the same fully qualified identity in separate modules are rejected.

The source endpoint is opt-in via the indexed source root. It defaults to 1,200 Unicode code points, caps requests at 4,000, and reports the continuation offset. Semantics returns five sites by default, provides a total count, and includes each explanation once per page. These defaults let a client request evidence around one symbol without downloading the complete graph. The Ollama experiment was excluded from milestone results.

The graph records the compile-time-selected declaration and how Java dispatches that kind of invocation. A method reference is stored as a reference, separate from a call. Reflection, generated runtime proxies, and execution-selected targets remain outside the evidence of a static snapshot.
