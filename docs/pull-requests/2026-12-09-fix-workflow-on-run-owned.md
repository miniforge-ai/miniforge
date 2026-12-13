<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): let a caller publish only once it owns the run

## Overview

Adds the `:on-run-owned` option to `run-pipeline`. The runner calls it with
the run id once the run's owner lock is held, before it acquires anything.
A start refused because the run is live never calls it.

## Motivation

`mf resume` checks that a run is not live by probing its owner lock, then
publishes on the run's stream, then calls `run-pipeline`, which takes the
lock. The probe releases the lock at once. Two resumes of the same run
started together both pass the probe, both publish, and only then is one
refused by the runner's lock.

Copilot found this on #2553, which publishes `:workflow/resumed` before
`run-pipeline`. The refused resume leaves a `:workflow/resumed` event for a
resume that never ran, numbered the same as the winner's. That PR's spec
says a refused resume publishes no `:workflow/resumed` event. The CLI
cannot close the window alone: the lock is taken inside `run-pipeline`. This
PR gives the caller a point inside the lock, and #2553 publishes there.

## Changes in Detail

1. `workflow/runner.clj`: inside `with-run-owner`, before
   `acquire-environment`, `run-pipeline` calls `(:on-run-owned opts)` with the
   run id when it is given. The docstring's pipeline line names the claim
   step.
2. `workflow/interface.clj` and `docs/architecture/workflow-component.md`:
   the option is listed with the other embedder options.
3. DAG sub-workflows build their options from a fixed key list
   (`dag_sub_workflow.clj`), so a child run does not inherit the hook.

## Testing Plan

1. New `run-pipeline-calls-on-run-owned-only-as-the-owner-test` in
   `run_owner_lock_test.clj`:
   1. The owner: called once with the run id while the lock names this run,
      and before the environment is acquired.
   2. A run whose lock another claim holds: refused with `:conflict`, the
      hook never called.
2. `run-owner-lock-test`, `runner-test`, `runner-lifetime-test` and
   `runner-pipeline-test`: 62 tests, 183 assertions, 0 failures.
3. With the call removed, the new test fails: only `:acquired` is
   recorded.

## Deployment Plan

None. Nothing passes the option until #2553.

## Related Issues/PRs

1. #2553: publishes `:workflow/resumed`; moves its publication into this
   hook after this merges.
2. #2599: `es/continue-sequence!`, which #2553 also moves into the hook so
   the run's saved sequence is read while the lock is held.

## Checklist

- [x] Tests added
- [x] Rules review against the pinned standards
- [ ] CI green
- [ ] Copilot review addressed
