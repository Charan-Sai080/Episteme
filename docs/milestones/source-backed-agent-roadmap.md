# Source-backed Java intelligence roadmap

The Apache Commons CSV benchmark identified a callback gap. The [Phase 6 delivery](phase-6-source-intelligence.md) implements an initial Maven-aware mode, source excerpts, and Java call-site explanations. The next work is to measure where those facts help and improve their coverage before investing in a dedicated agent or website.

## 1. Resolve Java using its build context

- Start with Maven projects. Resolve source roots, dependency classpaths, module boundaries, compiler release, and active profiles from the selected build. Evaluate Spoon's MavenLauncher or supply an explicitly resolved classpath.
- Index declarations and type hierarchies across batches. Preserve the distinction between inherited members, declared overrides, interface implementations, and external references.
- Test cross-module overrides, interface defaults, generic and covariant overrides, overloads, and unresolved dependencies. Publish resolution coverage and include unresolved references in the graph.
- Scope correctness to a known build configuration. Generated code, reflection, framework proxies, and dynamic loading need separate evidence. A promise of complete runtime coverage would exceed what the static graph can establish.

## 2. Put source evidence and language semantics in the graph

- Store repository-relative source ranges tied to the indexed input. Return exact snippets from that revision or report that source differs from the index.
- Record the compile-time call target, receiver type, invocation kind, and declared overrides. Represent analysis-derived runtime dispatch candidates separately from observed runtime targets.
- Add rule-generated explanations backed by source spans. For a virtual call, the graph can record the selected compile-time signature and explain that runtime dispatch can select an override. For an overloaded call, it can explain which signature the compiler selected using the call's argument types.
- Start with Java behaviors that can be verified on compiler-checked fixtures. The graph should expose facts and rule provenance that clients can render without a language model. Higher-level design intent still requires interpretation and source review.

## 3. Provide an agent interface and an evaluation harness

- Expose a small read-only MCP surface for symbol search, source excerpts, contracts, typed paths, and resolution coverage. Keep the existing CLI and REST interfaces available for clients that use other transports.
- Build a model-neutral harness around repository onboarding, change-impact prediction, patch-and-test tasks, and defensive dependency triage. Give each run a clean checkout and produce an evidence record with metrics.
- Use the harness to compare existing agents before writing a dedicated one. A reference agent becomes worthwhile if search, explanation, edit, and test orchestration consistently improves accepted patches or reduces cost.
- Keep the defensive review workflow focused on source evidence, known findings, remediation, and regression tests.

[Benchmark results](../benchmarks/commons-csv-pilot.md) · [Spoon launcher documentation](https://github.com/INRIA/spoon/blob/master/doc/launcher.md) · [Java method invocation specification](https://docs.oracle.com/javase/specs/jls/se26/html/jls-15.html#jls-15.12) · [MCP specification](https://modelcontextprotocol.io/specification/2025-03-26)
