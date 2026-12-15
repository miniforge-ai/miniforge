<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: Run a chain's steps in the repository holding its spec

## Overview

`mf chain run <chain-id> --spec <file>` now cuts each step's worktree from the repository holding the spec file.
Before, it used the repository of the working directory.

## Motivation

PR #2543 made `mf run <spec>` use the spec's repository. The chain runner has its own entry point, `run-chain!`, and
its context named no repository, so the workflow runner used its default, `"."`. A chain launched from another
repository's checkout then worked on that repository. The chain's input was wrong in the same way: its
`[:context :git-branch]` and `:git-commit` came from the working directory.

## Changes in Detail

1. `bases/cli/.../workflow_runner/chain.clj`: a new `spec-repository` finds the repository holding the spec file.
   `run-chain!` passes it to the chain engine as `:repo-path`, which every step's run inherits, and builds the
   context from it. `resolve-chain-input` reads the branch and commit from it.
2. `chain_repository_test.clj`: unit test for a spec inside and outside a repository, and for inline JSON.
3. `chain_repo_worktree_integration_test.clj`: a chain of two steps is run on a spec in another repository.

### Behavior notes

1. A chain with no spec file, with inline JSON input (which wins over a spec), or with a spec in no repository still
   runs in the working directory's repository.
2. Steps are still cut from `main` unless a step's input names a branch, as before.
3. Governed chains are refused before this code runs, as before.

## Testing Plan

1. `chain-repo-worktree-integration-test` runs the chain through the real chain runner, chain engine, workflow runner
   and worktree executor, in temp repositories. It fails with main's `chain.clj` and passes with the change.
2. `chain-repository-test` fails with main's `chain.clj` and passes with the change.
3. The existing tests of the chain runner (`runner-control-wiring-test`, `host-only-paths-test`) pass.

Not tested: a real `mf chain run` with an LLM.

## Deployment Plan

Ships with the next CLI build. No config or data migration.

## Related Issues/PRs

1. Same bug, other entry points: PR #2543 (spec runs), PR #2959 (a plan's tasks), PR #3018 (resumed runs),
   PR #3049 (the clone address of governed runs), PR #3050 (plan and DAG files).

## Checklist

- [x] Regression tests fail on main and pass here
- [x] clj-kondo and stratum-lint clean on changed files
- [x] Base branch: `main`; depends on nothing
