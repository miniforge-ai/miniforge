<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(gate): `:lint/required?` makes the declared lint mandatory

## Overview

Since #2793, the `:lint` gate runs the linters a repository declares as
`:lint/linters` in `.miniforge/config.edn`, read at the task's base commit.
A repository that declares none passes. This PR lets a repository say that
lint is required: with `:lint/required? true` beside `:lint/linters`, a
change cannot pass the gate unlinted.

## Motivation

The operator's rule for this work: linters come from config, never a
hard-coded clj-kondo, and "if a lint policy is in effect then we should fail
if one is not configured". The operator chose an explicit config flag as the
sign that the policy is in effect, since most repositories have no
`.miniforge/config.edn` and implement's default gates run in all of them.

## Changes in Detail

1. **`gate/lint/declaration.clj`**
   - The schema `Linters` becomes `Declaration`, a map of the two keys the
     gate reads: `:lint/linters` and the boolean `:lint/required?`. Other
     config keys are left alone.
   - `declaration` returns `:required?` with `:absent` and `:declared`.
     A config whose `:lint/linters` is missing or empty is `:absent`.
   - `uncovered-paths`: the changed paths whose extension no declared linter
     lists. A file with no extension, such as `Makefile`, is never covered.
2. **`gate/lint/check.clj`**
   - With the flag set and no linter declared, the gate denies with
     `:lint-undeclared`.
   - With the flag set, changed files that no declared linter covers deny
     with `:lint-uncovered`. The error names them in `:files` and in its
     message. Every declared linter still runs, so one denial carries both
     the linters' findings and the uncovered files.
   - When an artifact names one file as `:artifact/path`, only that file is
     checked for coverage, as only it is linted.
3. **`gate/messages/en-US.edn`**: `:lint/required-undeclared` and
   `:lint/uncovered`. Both name the config at the task's base commit and say
   to change it on the base branch, since the worktree's copy is not read.
4. **`.miniforge/config.edn`**: the comment documents the flag. This
   repository leaves it unset: its Markdown, shell and CI files have no
   linter here, so every docs change would deny.

## Behaviour changes

- **Undeclared and not required: unchanged.** The gate passes with no
  warning. An earlier draft warned here. #2796 then started passing
  implement's gate warnings to the reviewer and to the implementer's retry
  prompt as "check these". A warning the agent cannot clear, because the
  gate reads the config only at the base, would be noise in every review of
  every undeclared repository. The operator chose the silent pass.
- **A non-boolean `:lint/required?`** (for example `"yes"`) denies as an
  unusable declaration (`:lint-declaration`).
- **Read at the base only**, like the linters: a task that sets the flag to
  false in its worktree still gets the base's requirement.

## Testing Plan

- **`lint/check_test`**
  - `test-a-repo-without-a-declaration-passes-silently`: no config, and a
    config with `:lint/required? false` and no linters, both pass with no
    warning.
  - `test-required-lint-with-no-linter-denies`: `{:lint/required? true}`,
    with no linters and with an empty vector, denies with
    `:lint-undeclared`. A string flag denies with `:lint-declaration`.
  - `test-required-lint-denies-files-no-linter-covers`: covered files pass;
    `README.md` and `Makefile` deny with `:lint-uncovered` naming both; a
    worktree that drops the flag is still denied.
  - `test-an-unusable-declaration-denies` gains `{:lint/linters 5}`, which
    must deny as invalid, not throw.
- **Mutants**
  - Ignoring the flag, so coverage is always checked, fails
    `test-an-over-budget-file-denies-with-the-linter-output`.
  - Reading `:lint/linters` before the schema check fails the
    `{:lint/linters 5}` case.
- **Runs**
  - `lint.check-test` and `capabilities-test`: 27 tests, 75 assertions, all
    pass.
  - `lint-integration-test` and `lint-redirect-integration-test`, against a
    worktree of this repository: 5 tests, 16 assertions, all pass.
  - `bb pre-commit` passes, including stratum-lint and the commit budget.

## Deployment Plan

Merges to main. No migration: no repository sets the flag yet, and repositories
that do not set it behave as before.

## Related Issues/PRs

- #2793: `:lint` runs the declared linters.
- #2797: verify runs `:lint`.
- #2802: `gate/capabilities.clj` split.
- #2796: implement's gate warnings reach the reviewer and retry prompts.

## Checklist

- [x] Flag read at the base commit only
- [x] Undeclared repositories unchanged
- [x] Regression tests and mutants for each new outcome
- [x] PR doc
