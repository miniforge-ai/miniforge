<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): a run option that skips the execution environment

## Overview

`run-pipeline` takes a new option, `:skip-environment?`. Set to true, a local
run acquires no worktree, so it needs no git checkout. It is for workflows
whose phases only read and write data. It is off by default, so every
existing caller behaves as before.

A run that skips its environment but also needs one is refused with
`:anomalies/incorrect` before anything is acquired. These options need one:

- `:execution-mode :governed`;
- an `:executor` or `:environment-id` the caller acquired;
- a `:worktree-path` or `:sandbox-workdir`, which would hand phases a workspace
  whose work is never persisted;
- a `:resume-workspace` to restore;
- an `:expected-start-commit` to check.

## Motivation

Since #2677, a local run whose worktree cannot be acquired is refused.
Before it, the run went on without one. That is right for software-factory
work, which must not run against the host checkout. But an embedder whose
workflows only transform data now fails in two places:

- **Outside a git checkout**, as an installed desktop app's engine runs, the
  worktree executor cannot read the host's refs, and acquisition fails with
  `:host-git-snapshot-failed`.
- **Inside a checkout with private submodules**, the worktree's
  `git submodule update --init --recursive --checkout` clones them. A CI job
  without credentials for them fails, and a large one can time out.

Such a workflow never reads the worktree. This option lets its caller say so,
instead of the engine guessing from where it was started.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/runner_environment.clj` | `environment-options`: the options that need an environment, as data. `refuse-skipped-environment-conflict!` throws when `:skip-environment?` is set with one of them. |
| `workflow/runner_environment.clj` | `persist-workspace-at-phase-boundary!` gives a skipped run's skipped persist the reason `:environment-skipped`, logged at info rather than warn. |
| `workflow/runner_preparation.clj` | `acquire-environment` runs the refusal beside the other two, then returns `[nil opts]` for a skipped run, as it does for a pre-acquired environment. |
| `workflow/resources/.../en-US.edn` | `:env/skip-conflict`, the refusal's message. |
| `workflow/interface.clj` | `run-pipeline`'s docstring lists the option. |
| `docs/architecture/workflow-component.md` | The option, under run-pipeline Options. |

A skipped run is the path an unavailable local executor took before #2677:
no executor, no environment id and no worktree path in the context. Phase
boundary persistence already skips such a run, so nothing is committed from
the process's working directory. It logged a `:no-executor` warning at each
phase, which reads as lost work. A skipped run has no workspace to lose, so
its persist is logged at info with the reason `:environment-skipped`.

The refusal runs after `refuse-local-when-governed-required!`, so a config
that requires governed execution still refuses a skipped local run.

The option applies to the run it is given to and to the steps of a chain,
which inherit the chain's options. DAG child tasks build their own options
(`task-sub-opts`), so they still acquire worktrees.

## Testing Plan

- `runner_environment_skip_test`:
  - a skipped run acquires nothing and returns its opts unchanged;
  - a run without the option still acquires its worktree;
  - each of the seven options is refused with `:anomalies/incorrect`, names
    the option, and acquires nothing;
  - a skipped run's persist logs `:environment-skipped` at info.
- The neighbouring environment tests pass: `runner-preparation-test`,
  `runner-environment-test`, `runner-environment-persist-test`,
  `runner-environment-governed-required-test`,
  `runner-environment-codex-network-test` and `runner-extended-test`.
  Together with the new tests, that is 65 tests and 162 assertions with no
  failures.
- End to end, from a directory that is not a git checkout: Thesium's career
  workflow CLI tests, on this commit with the option set, pass. Without it
  they fail with `:host-git-snapshot-failed`.

## Deployment Plan

No configuration or migration. Callers opt in per run.

## Related Issues/PRs

- #2677, which made a failed local acquisition refuse the run.
- The Thesium workflows engine-pin bump sets the option in its career CLI.

## Checklist

- [x] Tests for the option and each refusal
- [x] Interface docstring and architecture doc updated
- [x] clj-kondo and stratum lint clean on changed files
- [x] Within the commit budget
