# Episteme benchmark on Apache Commons Statistics

This benchmark compared the same agent with ordinary repository tools and with Episteme available. In this run Episteme reduced wall time and total reported input tokens on both tasks. Both conditions reached the same measured correctness. Output generation was larger for the graph-assisted patch.

## Setup

- Apache Commons Statistics 1.2, commit 12587d692f92a16412ece93fd60abc3f6a986dbd. The default reactor declares seven child modules, and Maven mode indexed 135 active Java sources across five application modules. The entire checkout, including examples outside the default profile, has 199 production Java files. [Pinned source](https://github.com/apache/commons-statistics/tree/12587d692f92a16412ece93fd60abc3f6a986dbd)
- The exact Phase 6 engineering candidate was tree 416e01c434843d8f48d70a225b7d00231ddf1ad6. The resulting graph had 2,591 symbols, 1,531 contracts, 5,977 typed edges, 2,310 source spans, and 2,952 explicit call sites or method references. The classpath-aware index command took 15.63 seconds including Maven on the measured run.
- Four independent Codex sessions used gpt-6.3-astra at medium reasoning effort, Java 21, the same task prompts, and separate clean checkouts. The assisted sessions also received the local Episteme route descriptions. Search and traversal calls were verified in their tool records. The baseline pair ran on December 30, 2026. The assisted pair ran on December 31 after work resumed. Each pair ran concurrently. The timing comparison is descriptive because the runs occurred at different times.
- The coordinator graded onboarding against pinned source without blinding. Coding patches were graded using the same eight held-out tests in the distribution and inference modules, then the normal inference Maven reactor with its dependencies. The Ollama comparison was excluded at the user's request.

## Results

| Task | Condition | Score | Wall time | Input tokens | Cached input | Output tokens |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Onboarding | Local tools | 10/10 rubric items | 59.96 s | 90,295 | 77,936 | 1,812 |
| Onboarding | Local tools and Episteme | 10/10 rubric items | 52.15 s | 56,960 | 46,038 | 1,708 |
| Code change | Local tools | 8/8 held-out; 48,491 passed | 131.74 s | 267,189 | 251,387 | 3,399 |
| Code change | Local tools and Episteme | 8/8 held-out; 48,493 passed | 114.71 s | 262,574 | 245,811 | 4,204 |

Both full patch verifications had zero failures or errors and 48 skips. The difference in passed tests comes from two additional agent-authored cases in the graph-assisted patch. The eight grader tests were identical. Input totals include cached input across repeated model calls. Uncached input was 12,359 versus 10,922 for onboarding and 15,802 versus 16,763 for the change. These are cumulative usage counters. They do not measure peak context or price. Agent wall time includes each agent's own Maven work and excludes indexing and independent grading.

### Onboarding

Trace exact binomial testing from the inference module through distribution implementations and the search callback. The ten criteria cover default and configured alternatives, module dependency, interface and inheritance, lower-tail inequality, upper-tail inequality, two-sided search, callback behavior, statistic and result, validation with an endpoint, and compile-time versus runtime semantics. Both answers satisfied all ten with code references. The baseline gave a zero-success example with nonzero trials. The assisted answer described the zero-trials endpoint and its NaN statistic.

### Code change

Implement an opt-in mid-p policy for binomial testing across the distribution and inference modules. This required new binary-compatible default methods on the distribution interface and an immutable inference option, while preserving exact defaults, numerically stable tails, validation, and tie behavior. Held-out tests exercised integer boundaries and support boundaries, tiny upper-tail probabilities, central mass, two-sided ties, configuration order and reset, degenerate trials, and integrated inference accuracy. Both solutions met the contract in the measured tests. Each agent changed four files. Injecting the held-out tests for independent grading added a fifth path to each working checkout after the patches were captured.

### Remaining gaps

The assisted model used symbol search for both tasks and immediate downstream traversal on onboarding. Neither task used the new snippet or semantics endpoint during the agent run, so the benchmark does not isolate their impact. Separate API checks verified those endpoints. On the benchmark's binomial test symbol, the default source page was 1,569 JSON bytes and the default five-site semantics page was 1,811 JSON bytes. The graph records the bound method reference to logProbability and the callback invocation inside Searches separately. It does not assert that every functional-interface invocation reaches that specific target.

The result is one paired observation per task. The faster onboarding run would still cost more wall time than its baseline if it had to create this graph solely for that one session. The shared-index case and larger, repeated trials remain the relevant follow-up. Small-model accuracy and token efficiency remain unmeasured.

[Source intelligence delivery](../milestones/phase-6-source-intelligence.md)

[Benchmark prompts, answers, metrics, patches, and grading evidence](evidence/commons-statistics-evidence.zip)
