---
name: milestone-loop
description: Run Episteme's planner, architect, task manager, implementer, and independent reviewer loop for an authorized milestone.
argument-hint: "[milestone ID or scoped goal]"
---

Run this sequence in the main session using the repository's custom subagents. The main session coordinates every handoff and remains responsible for the review gate. Use the supplied milestone ID or goal: $ARGUMENTS.

1. Capture `git status --short`, relevant staged and unstaged diffs, and relevant untracked file contents before any edits. Keep the baseline available throughout the run so reviewer handoffs distinguish new work from existing changes. Read `docs/progress.md` and the target milestone notes. On resume, verify previously recorded approvals against subsequent changes before selecting the first pending unit with satisfied dependencies.
2. Dispatch `planner` and wait for its evidence, scope, and acceptance criteria. Hand that result to `architect` and wait for the design. Hand both results to `task-manager` and wait for the dependency-ordered milestones and granular units. Record the resulting plan in the relevant milestone document, preserving applicable existing notes. Keep granular status there and milestone status in `docs/progress.md`.
3. Dispatch `implementer` for the first ready unit with its criteria, intended scope, baseline, and verification commands. Wait for the implementation and test report.
4. Capture the unit's current delta, including new files. Give `reviewer` the unit ID, criteria, design constraints, delta from baseline, touched files, implementer results, and independent verification evidence the main session can gather. Use a reviewer session distinct from the implementer. Ask for a verdict tied to this revision.
5. On `CHANGES REQUIRED`, return the findings to `implementer` for the same unit, rerun affected checks, and send the revised delta and finding-by-finding responses to `reviewer`. Repeat until `GREEN FLAG`. For design or scope changes, repeat the affected planning stages before implementation. On `BLOCKED` or an unavailable reviewer, resolve in-scope blockers and retry. If progress requires missing access, evidence, or a decision, record what is needed and leave the unit open. Treat missing or ambiguous verdicts as unapproved.
6. After `GREEN FLAG`, record the approved revision or diff reference, verification, and review result with the unit. Continue in dependency order. Reopen any approval whose criteria are affected by later changes and review those criteria again.
7. After all units pass, rerun the milestone integration check and send the cumulative delta to the reviewer. Use the same fix-and-review loop for integration findings, reopening affected units. Mark the milestone complete in `docs/progress.md` only when the integration revision has a `GREEN FLAG`. Stop at the authorized scope. Commit, push, or publish only when requested.

The workflow covers Episteme development and defensive review, including correctness checks, secure defaults, and remediation.
