<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a DAG task's run takes its parent's deadline

## Overview

A governed run's DAG task runs stopped 6 hours after their own start, or
at the parent's deadline when that came first. A run given
`mf run --max-time 12h` therefore ran 12 hours, while each of its task
runs stopped 6 hours in. Now a run another run starts takes that run's
deadline when it sets no limit of its own. The 6-hour default applies
only to a run that no deadline of a run that started it bounds.

## Motivation

The trace on main after #3339:

1. `task-sub-workflow` builds a DAG task's workflow from `:workflow/id`,
   `:workflow/version`, `:workflow/name` and `:workflow/pipeline` only.
   It has no `:workflow/config`, so a task's run never has a
   `:max-total-time-seconds` of its own.
2. `task-sub-opts` passes the parent's `:execution/time-limit` as
   `:run-time-limit`, and of the run's options only
   `run-environment-option-keys`, so `:max-time-seconds` does not reach a
   task's run.
3. `with-run-time-limit` then took the earlier of the parent's deadline
   and the task's own limit, which, with no flag and no workflow limit,
   was the 6-hour default from the task's own start.

PR #3339 describes a DAG task's run as stopping "no later than its
parent's deadline, and sooner when its own limit ends first: its
workflow's `:max-total-time-seconds`, else 6 hours from its own start".
The workflow clause never applied to a DAG task, by point 1. The default
clause cut every task run under a parent of more than 6 hours. The Known
limits of PR #3339 name that case as item 2, and this PR removes it.

## Changes in Detail

1. `runner-time-limit/with-run-time-limit`: the runner default applies
   only when OPTS carry no `:run-time-limit` deadline. `--max-time` and a
   workflow's `:max-total-time-seconds` still apply under a parent's
   deadline (`sets-own-limit?`), and the earlier of the two is kept. The
   check is on the keys, not their values, so a run that sets either key
   to nil still throws, as before, instead of running with no limit. So:
   1. A DAG task's run under a parent's deadline stops at it, whatever
      the parent's limit.
   2. A run whose own limit ends before the deadline it was given keeps
      its own.
   3. A governed run with no deadline given still gets 6 hours.
   4. A local run is unchanged: it takes a deadline it is given and has
      no limit of its own.
   5. The CLI's two computations of one run's limit, before the capsule's
      setup and in the runner, still agree. With `--max-time` or a
      workflow limit the second takes the earlier deadline, the CLI's.
      With neither it now keeps the CLI's deadline instead of computing
      the same value again.
2. Text that now says what the code does:
   1. `task-sub-opts`'s docstring and comment: a task's run stops at the
      parent's deadline, since its workflow sets no limit and `--max-time`
      is not passed.
   2. The `runner-time-limit` namespace and `with-run-time-limit`
      docstrings, and `runner-preparation/acquire-environment`'s, which
      now says a run carries the deadline it was given when it sets no
      limit of its own.
   3. The `:governed-time-limit-seconds` comment in defaults.edn and the
      `runner-defaults/governed-time-limit-seconds` docstring: the default
      is for a governed run that no deadline of a run that started it
      bounds.
   4. docs/configuration.md: the DAG task runs a governed run starts
      "stop at it too".
   5. N11 §2.2, the Time boundary, gains: "A run that another run starts
      MUST stop no later than that run's deadline, and MUST take that
      deadline when it sets no limit of its own."
3. Unchanged, because each is still true: `:status/pipeline-timeout` ("the
   runs it starts stop no later") and the `max-time` namespace
   docstring. #3339's PR doc stays as written.

## Testing Plan

New rows, each under 2 ms warm, in the workflow component's tests:

1. `run-deadline-inheritance-test`:
   1. `test-a-child-with-no-limit-of-its-own-takes-the-parents-deadline`:
      a governed child whose workflow sets no limit, under a parent
      deadline more than 6 hours away, gets the parent's deadline.
   2. `test-a-dag-task-run-stops-at-its-parents-deadline`: through
      `task-sub-workflow` and `task-sub-opts` of a governed parent with
      `--max-time 12h`. The task's workflow has no `:workflow/config`,
      its opts are governed and carry no `:max-time-seconds`, and its run,
      started 10 s in, stops at the parent's deadline.
2. `runner-time-limit-test`:
   1. `test-a-runs-limit-computed-again-is-the-first`: for `--max-time`,
      a workflow limit, and neither, the limit computed again a second
      later equals the CLI's.
   2. A row in `test-a-governed-runs-max-time-takes-the-place-of-its-workflows-limit`:
      a deadline already in opts and a flag that ends 30 s before it give
      the flag's limit.

The existing rows stay as they were, the local child's included.

Mutants, each applied in memory and killed:

1. The default applied whatever the parent's deadline (the old code).
2. The workflow limit ignored under a parent's deadline.
3. The parent's deadline left out of the minimum.
4. No default for a run with no deadline.
5. The second computation starting the limit at its own NOW-MS.
6. The second computation's own limit replacing the deadline in opts.
7. `task-sub-opts` dropping `:run-time-limit`.
8. `task-sub-opts` passing `:max-time-seconds`.
9. `--max-time` ignored under a deadline in opts.

Baseline and restored runs: 0 failures, 0 errors.

Nineteen test namespaces cover the run's deadline, `task-sub-opts` and
`--max-time` across the workflow component, the CLI and the project.
They ran on this branch: 164 tests, 610 assertions, 0 failures, 0
errors.

## Deployment Plan

None. #3339 is merged.

## Related Issues/PRs

1. #3339 (merged): `mf run --max-time`; its Known limits item 2 is fixed
   here.
2. #3338 (merged): a nested run keeps its parent's deadline.
3. #3328 (merged): a governed run's deadline.
4. N11 §2.2.

## Checklist

1. The default stays in defaults.edn; no new code default.
2. clj-kondo is clean on the changed files.
3. The new tests take under 100 ms and stay in the component.
4. Each new row kills a mutant.
