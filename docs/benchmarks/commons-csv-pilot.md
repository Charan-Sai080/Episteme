# Episteme pilot on Apache Commons CSV

This pilot measured whether the current graph improves two agent tasks over a normal local checkout. It found equal task correctness and higher reported input token totals and wall time when the graph was available. The result applies to this small repository and these tasks.

## Setup

- Repository: Apache Commons CSV 1.14.1 at commit e14ef86d34211f9d1b9b6040c5f6dbafc93ba907. The benchmark used four fresh checkouts of that revision. [Pinned source](https://github.com/apache/commons-csv/tree/e14ef86d34211f9d1b9b6040c5f6dbafc93ba907)
- Episteme: c205e35, packaged from a clean local clone using Java 21. Its index covered production source only, with 12 Java files, 622 symbols, 280 contracts, and 1,355 edges. The observed cold indexing command took 1.12 seconds, separately from agent timing.
- Agent: fresh Codex sessions with gpt-6.3-astra and medium reasoning effort. Both conditions could use the same local source tools and Maven. Explicit web search was disabled. In the graph condition, the same task text was supplemented with local REST endpoint instructions, and successful graph lookups were verified. Runs executed concurrently on one machine.
- Scoring: the coordinator checked onboarding answers against source and evaluated the patches with the same held-out tests added after agent completion. Onboarding scoring was not blinded. There was one run per task and condition.

## Results

| Task | Condition | Correctness | Wall time | Input tokens | Cached input | Output tokens |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Onboarding | Local tools | 8/8 rubric items | 41.84 s | 84,620 | 74,467 | 1,451 |
| Onboarding | Local tools and Episteme | 8/8 rubric items | 50.14 s | 90,381 | 80,393 | 1,786 |
| Code change | Local tools | 6/6 held-out tests | 60.47 s | 88,344 | 81,016 | 1,601 |
| Code change | Local tools and Episteme | 6/6 held-out tests | 64.01 s | 127,151 | 119,228 | 1,967 |

Input counts are the Codex turn totals over model calls and include cached tokens. They measure cumulative token use, rather than peak context-window occupancy or dollar cost. Uncached input was 10,153 versus 9,988 for onboarding and 7,328 versus 7,923 for the patch. Indexing and independent grading were excluded from agent wall time.

### Onboarding

The model had to explain how CSV input with an inferred header becomes named record values. Each answer earned one point for source-backed correctness on reader setup and ownership, inferred headers, optional explicit-header skipping, lazy iteration and tokenization, numeric and named lookup, duplicates, error handling, and a format-dependent behavior. Both distinguished inferred headers from explicit skipping and caught the Javadoc discrepancy on iterator errors. The baseline additionally spelled out the difference between ALLOW_EMPTY and ALLOW_ALL. The graph-assisted answer omitted that distinction while getting last-occurrence lookup correct.

### Code change

The model was asked to add CSVParser.getRecords(int maxRecords) while preserving the current cursor, prefetched data, format limits, and error semantics. Both patches used the existing stream with a per-call limit and kept the existing overload unchanged. Both added four focused tests. The six held-out checks covered record order and continuation, zero without prefetch, negative without advancing, a prefetched record, configured limits and EOF, and inferred headers with record metadata. Both produced the same production implementation. Independent Java 21 Maven runs reported 933 tests per patch, with 922 passed, 11 existing skips, and no failures or errors. The six held-out tests were inserted in the existing parser test class after the sessions and checked individually in the Surefire reports. Both used the already published 1.14.1 version in the new method's Javadoc tag, which would need the intended release version for an upstream submission.

### A graph miss that mattered

The downstream API from CSVParser.getRecords() reached stream() and iterator(), but did not reach the inner iterator callback or nextRecord(), even with a depth of 10, a limit of 500, and no truncation. The stream goes through JDK iterator and spliterator abstractions, so the graph loses the callback hop. Starting directly at nextRecord() did expose the call to Lexer.nextToken(). Both agents recovered the missing link by opening the source.

## Interpretation

The graph did not improve measured correctness, token totals, or time on these two tasks. It gave the assisted agent useful starting points, but the agent still needed source reads and spent additional calls on graph queries. Apache Commons CSV is a real project with a compact production source tree. It leaves the larger-codebase value proposition open. A stronger follow-up should include multi-module interfaces, inherited implementations and callback-heavy code, multiple paired runs, and blinded answer grading.

[Source-backed intelligence roadmap](../milestones/source-backed-agent-roadmap.md)

[Benchmark prompts, answers, metrics, patches, and grading evidence](evidence/commons-csv-pilot-evidence.zip)
