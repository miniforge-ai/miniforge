<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(gate): a checkout below its repository's top is refused

**Branch:** `fix/gate-checkout-below-top`
**Base:** `main`

## Overview

Every gate that runs through `git-change/checked` (`:lint`, `:format`, `:stale-references`, `:syntax` and
`:no-secrets`) first reads where its checkout sits in its repository. A checkout below the repository's top is
refused, naming the prefix. A read that gives no answer denies as unfinished. The stale-references gate also reads
the prefix of the worktree it reads on the host.

## Motivation

The gates that read a checkout take it to be its repository's top. This makes that a checked condition: a checkout
below the top is refused before any check reads it.

## Changes in Detail

1. `git-change`:
   1. `checked`, when the context names a checkout, runs `git rev-parse --show-prefix` there through `run`, once per
      gate run, before the check.
   2. An empty prefix runs the check.
   3. A prefix gives `below-top-denial`: one `:checkout-below-top` error naming the checkout and the prefix, its text
      also its `:check/unfinished`.
   4. A read with no answer gives the unfinished denial. It is never read as an empty prefix.
2. `stale-references/check`: the check reads its worktree, `:execution/worktree-path`, on the host by `git -C`. In a
   governed run that is not the capsule checkout `checked` reads, so the check's first read of its worktree is
   `git rev-parse --show-prefix` there, in place of `git rev-parse --git-dir`. A prefix gives `below-top-denial`; a
   read with no answer denies as unfinished, as the `--git-dir` read did.
3. `config/gate/messages/en-US.edn`: `:git-change/below-top`.
4. Tests: `git-fixtures/at-top` wraps a `subprocess/run-bounded` stand-in so that the prefix read answers with an
   empty prefix. The stand-ins that answer every command with output use it.

## Behavior changes

1. The lint, format, stale-references, syntax and secrets gates refuse a checkout below its repository's top, naming
   the prefix.
2. A checkout in no repository: the prefix read fails there, so each of the five gates denies as unfinished, by its
   own unfinished error (`:<gate>-git-unfinished`). The lint and format gates passed such a checkout before; the
   stale-references, syntax and secrets gates already denied it as unfinished.
3. The persist step's secrets scan, `gate/outgoing-secrets`, does not read the prefix. Its `git add -A` stages the
   whole tree from a checkout below the top, so it scans the whole repository and needs no prefix check (Testing 2.2).

## Testing Plan

1. `git-unfinished-gates-test/test-each-gate-reads-the-checkout-prefix-first` (new, stubbed `subprocess/run-bounded`):
   the prefix read exiting 128, or stopped at its deadline, denies each gate as unfinished with no other command run;
   a prefix of `src/` refuses each gate as below the top, naming the prefix, with no other command run.
   `test-stale-references-denies-when-a-git-read-does-not-finish`: the stale-references check's own prefix read
   stopped at its deadline denies the gate as unfinished, and that read giving `src/` while the checkout's read gives
   none refuses it as below the top.
2. `gate.checkout-below-top-integration-test` (new, projects/miniforge/test, real git):
   1. `test-a-checkout-below-the-repository-top-is-refused-by-each-gate`: a local run whose worktree path is the
      repository's `src/`, and a governed run whose capsule checkout is `src/`, give each gate one
      `:checkout-below-top` error, marked unfinished, naming `src/`. A governed run whose capsule checkout is the
      repository's top and whose host worktree path is `src/` gives the stale-references gate that error. With the
      repository's top as the checkout, the syntax gate reads the change and finds `src/a.clj`'s error.
   2. `test-the-persist-scan-from-a-checkout-below-the-top-reads-the-whole-tree`: from a checkout at `src/`, on the
      host and in a capsule, `gate/outgoing-secrets` gives `:secrets-detected` for a secret committed in `src/`,
      committed at the top, or in an untracked file at the top, naming the file from the repository's top.
   3. `test-a-checkout-in-no-repository-denies-each-gate-as-unfinished`: a local run whose worktree path is a
      directory in no repository gives each of the five gates its own unfinished error.
3. Changed tests: `git-change-cleanup-test`, `git-change-run-test` and `git-unfinished-gates-test` wrap the stand-ins
   that answer every command with output in `git-fixtures/at-top`.
4. Babashka, the gate component's 46 test namespaces with `gate.checkout-below-top-integration-test`,
   `gate.git-change-integration-test`, `gate.git-change-interrupt-integration-test` and
   `gate.no-secrets-failed-read-integration-test`: 489 tests, 2380 passing assertions, 6 failures, 1 error. These are
   the results #3644 reports, from tests this PR does not change: the two rows of
   `format-test/test-a-formatter-is-given-no-path-text-cannot-name` and the four of
   `path-check-test/test-a-linter-is-given-no-path-text-cannot-name` on this macOS host, and Babashka's refusal to
   construct a `StackOverflowError` in `git-change-test`.
5. JVM: the gate component's 46 test namespaces, 467 tests, 2209 passing assertions, the same 6 failures, 0 errors; the
   project's gate namespaces and `phase-software-factory.task-base-test`, 88 tests, 431 assertions, 0 failures, 0
   errors. Under Babashka, the test namespaces of workflow, phase-opsv, pr-lifecycle, phase-software-factory and
   phase-deployment, with 28 project namespaces: 3040 tests, 1 failure and 4 errors, the same rows as before the
   stale-references change and from tests this PR does not change; the four of them Babashka cannot load
   (`pr-lifecycle.fix-loop-head-test`, `workflow.checkpoint-usage-test`, `workflow.runner-time-limit-test`,
   `phase-opsv.prometheus-jvm-test`) pass on the JVM: 71 tests, 292 assertions, 0 failures, 0 errors.
6. Times, warm best of three under Babashka: 0 ms for `test-each-gate-reads-the-checkout-prefix-first` and
   `test-stale-references-denies-when-a-git-read-does-not-finish`; 800 ms and 2017 ms for the two project tests that
   build repositories, and 82 ms for the no-repository row, which shares their namespace.
7. Mutants: 10 of 10 killed. No prefix check, against the unit test, against the below-the-top project test and
   against the no-repository project test; a failed prefix read taken as the top; a failed prefix read that runs the
   check, which the unit test kills (the no-repository row still passes with it: the prefix read goes through `run`,
   so its failure is a watched ending that denies the gate as unfinished); the persist scan's `git add -A` given a `.`
   pathspec, which stages only the checkout's directory; the stale-references check's prefix denial dropped, against
   the unit test and against the project test; and the stale-references check's `--git-dir` read put back, against
   the unit test and against the project test.

## Size

244 reportable lines from main (00ec77d4c9), under the 600-line budget: 41 source, 203 test. Six commits, of 153
lines (the prefix check, its message and its tests), 25 (the persist-scan row), 28 (two gate tests run from a
checkout at its repository's top), 13 (the no-repository row), 15 (the stale-references check's prefix read and its
project row) and 16 (its unit rows), and merges, which add none.

## Deployment Plan

No migration. A run whose checkout is below its repository's top stops at these gates.

## Related Issues/PRs

Follows #3644 (`fix/gate-syntax-secrets-failed-reads`, merged), which registers `:syntax` and `:no-secrets` through
`git-change/failing-closed`.

## Checklist

- [x] New assertions fail without the code under test (mutation check)
- [x] Stratum lint, clj-kondo, commit and PR budgets pass
- [ ] Copilot review comments answered
