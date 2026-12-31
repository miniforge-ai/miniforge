<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed task's host worktree is cut from the run's spec branch

## Layer

`workflow`: the options a DAG task's run is given, and how a governed environment's host worktree is acquired.

## Overview

A governed DAG task runs in a capsule beside a host worktree. The capsule is cloned at its parent's branch and merges
its other parents. The host worktree is now cut from the run's spec branch, the branch the run's root tasks start from.

## Motivation

A governed task's parents push their branches from their own capsules, so those branches are not on the host. The
host worktree is cut from a branch the host has.

## Changes in Detail

1. `dag-sub-workflow/task-sub-opts`: a task of a governed run gets `:host-base-branch`, the run's spec branch
   (`dag-plan/default-spec-branch`). A run started from a detached checkout has `HEAD` as its spec branch, and the
   worktree executor cuts the worktree at that commit. A task with no deps already had the spec branch as its
   `:branch`, so its host worktree's base is the same.
2. `runner-preparation/acquire-environment` passes it to `runner-environment/acquire-execution-environment!`, which
   puts it in the environment config.
3. `governed-environment/host-worktree-config`: the config the host worktree is acquired with. With a host base, its
   `:branch` is the host base. It never has merge parents. Without a host base, as for a governed run that is not a
   DAG task, the config is otherwise unchanged.
4. `governed-environment/acquire!` acquires the host worktree with that config. The capsule gets the config as
   before, without `:host-base-branch`: the parent's `:branch` and the merge parents.
5. When the spec branch does not resolve on the host, the worktree executor's own fallback applies
   (`provision/create-worktree`): the worktree starts at the repository's HEAD. The integration row asserts this base.

## Testing Plan

1. `governed-host-base-test`:
   1. `host-worktree-config` with a host base and without one (under 1 ms).
   2. A one-parent and a two-parent governed task, built by each run kind's real builder (`execution-dag/dag-context`
      and `configurable-dag/execute-dag-for-plan`), through `task-sub-opts`, `runner-preparation/acquire-environment`
      and `governed-environment/acquire!`. The host worktree's config has the spec branch and no merge parents. The
      capsule's has the parent's branch and, for two parents, both parents with their commits (3 ms).
2. `governed-host-base-integration-test`: the worktree executor over a real repository. A host base that resolves
   gives a worktree at its commit; one that does not gives a worktree at the repository's HEAD (980 ms).
3. The new rows with `governed-environment-test`, `dag-governed-parents-test`, `dag-task-environment-test`,
   `runner-time-limit-test` and `dag-governed-parents-integration-test`: 42 tests, 187 assertions, 0 failures.
4. Six mutants, each killed: no host base in the task's options, the host base not passed by the preparation step,
   the host base left out of the environment config, the host worktree keeping the merge parents, the host worktree
   keeping the parent's branch, and the capsule acquired with the host worktree's config.

## Deployment Plan

No configuration or migration. A governed DAG run started after this change cuts each task's host worktree from its
spec branch.

## Related Issues/PRs

1. #3690 passes a governed task's parents to its capsule.

## Size

178 reportable lines in three commits, under the 600-line budget.

## Checklist

- [x] A governed task's host worktree is cut from the run's spec branch
- [x] Its capsule keeps the parent's branch and merge parents
- [x] A spec branch the host cannot resolve gives a worktree at the repository's HEAD, asserted by a row
