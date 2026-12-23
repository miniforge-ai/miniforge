<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG run keeps its tasks' pull requests and skips work they did

## Overview

When the plan splits a spec into a DAG, each task runs implement through
release on its own branch and opens its own pull request. After the DAG the
run went on through its own review and release, and could redirect back to
its own implement. This change makes the run treat the tasks' pull requests
as what it delivered:

- A pipeline entry marked `:skip-after-dag? true` is recorded as skipped once
  the DAG's tasks have opened pull requests. canonical-sdlc marks review and
  release.
- The run keeps the tasks' pull requests as `:execution/dag-pr-infos`.
- Once the tasks have opened pull requests, a failed phase ends the run
  instead of taking its `:on-fail` redirect.

## Motivation

Today, a canonical DAG run that passes reaches the run's own review and
release with the tasks' work only on the task branches. That review judges a
tree without the tasks' changes, and that release would open a second pull
request. A later change lands the combined task output in the run's checkout
before verify. Without this change, that later change would make the run's
release open a duplicate pull request holding every task's work.

A redirect after the tasks opened their pull requests sends the run to its own
implement. With release skipped, nothing that implement writes would ship, so
the run would spend its redirects on work it throws away.

The interceptor DAG path never set `:execution/dag-pr-infos`; only the older
configurable DAG path did. Observe, the run's terminal event and the CLI's
result display all read that key, so they saw no pull requests for a DAG run.

## Changes in detail

- `execution-lifecycle/execute-phase-lifecycle`: when the interceptor's
  pipeline entry has `:skip-after-dag? true` and the run's DAG tasks opened
  pull requests (`:execution/dag-pr-infos` is set), record `phase/skipped`
  with reason `:dag-tasks-did-phase` instead of running enter, gates and
  leave. A phase's leave records its duration and artifacts, so the skip
  records its own: 0 ms and none. A current event stream refuses a phase
  completion without both, and that refusal fails the run.
- `execution-dag/apply-dag-success`: keep the DAG result's `:pr-infos` as
  `:execution/dag-pr-infos`, also when copying the tasks' changes fails the
  run.
- `execution-dag/redirected-after-delivery?` and `record-delivered-failure`,
  used by `execution-step/advance`: when a transition raised the redirect count
  in a run that holds task pull requests, fail the run instead. The failure
  adds an `:execution/errors` entry and a response-chain failure
  (`:anomalies.workflow/dag-delivered-phase-failed`), as other pipeline
  failures do. The entry's message ends with the failed phase's reason, and
  the entry carries the phase's cause and error data, so the run's failure
  keeps the cause and class it would have had. It selects that failure as the
  run's failure event does (`failure-source/select-failure`, given the
  attempt's execution error): a thrown `:enter` keeps its exception as the
  cause, and an exception's class in the error's `:data` keeps its class.
  Infra retries of the same phase and cancels do not raise the
  redirect count and are unchanged.
- `canonical-sdlc-v2.0.0.edn`: review and release carry `:skip-after-dag? true`.
- `docs/user-guide/phases.md`: a section on plans split into tasks.

### Behavior changes to note

- A canonical DAG run whose tasks open pull requests now ends at verify's
  result: review and release are skipped, and observe runs.
- Observe now monitors a DAG run's task pull requests, as it does for a
  single-PR run. It starts the monitor on a detached future and returns, so
  the run is not held.
- The run's terminal event and the CLI's result display now list those pull
  requests.
- `:simple` and quick-fix have no release, so their DAG tasks open no pull
  requests and their redirects are unchanged.
- A canonical DAG run whose tasks opened no pull requests still runs its own
  review and release.

The phase registry's `PhaseConfig` schema is an open map, so the new key needs
no schema change. It was left out of the schema because the registry
namespace already exceeds the stratum-lint layer limit on main.

## Testing plan

- `dag-delivered-run-test` runs a pipeline through `execute-phase-step` after
  `apply-dag-success`:
  - the run keeps the tasks' pull requests, and leaves the key out when there
    are none
  - after a DAG, marked phases are skipped and recorded as skipped
  - through the runner's phase callbacks on a current event stream, each
    skipped phase's completion is published with outcome `:skipped`, 0 ms and
    no artifacts, and the run reaches the next phase
  - after a DAG whose tasks opened no pull requests, a verify failure
    redirects to the run's implement, and review and release run
  - the delivered failure keeps the phase's reason, cause and failure class,
    the class an exception names in its error data, and a thrown `:enter`'s
    exception as the run's cause
  - a DAG whose changes cannot be copied fails the run and keeps the tasks'
    pull requests
  - without a DAG, the same pipeline enters every phase
  - a verify failure after delivered pull requests fails the run with the new
    error and response-chain failure; without pull requests it redirects
- The new tests fail with the source changes reverted: verify redirects to
  implement and loops.
- The workflow component's full test suite passes.

## Deployment plan

No migration. A resumed run keeps `:execution/dag-result` and
`:execution/dag-pr-infos` through its checkpoint, so it skips the same phases.

## Related work

First of the changes that make a run verify its DAG tasks' combined output.
The next one lands that output in the run's checkout before verify.

## Checklist

- [x] No commented-out tests
- [x] New behavior has tests
- [x] Docs updated (`docs/user-guide/phases.md`)
- [x] Focused PR
