<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): spec for already-done claims that name their tests

## Overview

Adds `work/already-done-claims-run-named-tests.spec.edn`. An implementer that
reports a task already done must name, for each acceptance criterion, the test
var that shows it holds. Verify then runs exactly those vars, and the
`:tests-pass` gate passes the claim only when every named test ran and passed.

The spec covers Clojure worktrees, whose tests are `clojure.test` vars. In a
Cargo or npm worktree, where verify runs `cargo test --workspace` or `npm test`
(`infer-test-command`), an already-done claim keeps today's check.

## Motivation

Today verify accepts an already-done claim when the change-aware test command
ran at least one test and none failed (`:already-done-claim?` in
`phase_software_factory/verify.clj`, judged by `check-phase-test-result` in
`gate/test.clj`). Nothing ties the tests that ran to the task's criteria, so a
claim can pass on tests for unrelated code while a criterion is unmet. The
maintainer decided that an already-done claim runs the tests the claim names.

## Changes in Detail

| File | Change |
|------|--------|
| `work/already-done-claims-run-named-tests.spec.edn` | New spec: claim shape (`:tests` with one entry per criterion), a babashka task that runs named test vars on the `-M:test:dev` classpath, and the `:tests-pass` rules for a claim; tier `:high`, theme `:dogfood-resilience` |
| `work/QUEUE.md` | Regenerated with the new row |
| `docs/pull-requests/2026-12-23-claude-already-done-named-tests-spec.md` | This doc |

## Testing Plan

- The spec reads as EDN and carries every key `work-spec-authoring` requires.
- `bb work:queue` lists it under Dogfood resilience.
- Each function, file and key the spec names exists on main.

## Deployment Plan

None. Spec only.

## Related Issues/PRs

- The already-done check this spec replaces is described in
  `docs/pull-requests/2026-12-11-claude-simple-workflow-runs-tests.md`.

## Checklist

- [x] Names functions and files, not line numbers
- [x] One acceptance criterion per observable behaviour
- [x] No code changes
