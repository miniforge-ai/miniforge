<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a nested run keeps its parent's deadline

## Overview

PR #3328 gives a governed run a deadline (N11 §2.2) and bounds that run
and its capsule. This PR, stacked on #3328, bounds the runs it starts:

1. A DAG task runs as its own sub-workflow.
   `dag-sub-workflow/task-sub-opts` now passes the parent's
   `:execution/time-limit` as the task run's `:run-time-limit`.
   `with-run-time-limit` (from #3328) keeps the earlier of that deadline
   and the child's own, so a child never outlives its parent. A child
   acquired after the deadline launches nothing and fails with the
   run's timeout.
2. `llm/call-with-cancel-signal` now keeps the check already bound: a
   call is cancelled when the enclosing check or the new one says so.
   Before, a nested run's binding replaced its parent's, so the task's
   LLM calls ignored the parent's cancel and deadline.
3. The DAG loop starts no new batch once the deadline has passed. The
   DAG ends with `:success? false` and an `:anomalies.executor/timeout`
   error, the tasks it did not reach stay unreached, and the warning
   `:dag/deadline-passed` is logged. A DAG paused past its deadline
   leaves the pause wait and takes the same path.

## Motivation

Copilot's first review of #3328 (thread 5053150810) and a security review
of the same head found that a parent's deadline did not reach the runs a
DAG phase starts. On #3328's base:

1. `task-sub-opts` passes neither `:run-time-limit` nor
   `:execution-mode`, so each task's `run-pipeline` runs as a local run
   with no deadline.
2. The task's runner binds its own cancel check with
   `llm/call-with-cancel-signal`, which replaced the parent's. The task's
   LLM calls, on the task's thread and the futures it starts, no longer
   saw the parent's deadline.
3. The DAG loop checks the operator's pause and cancel between batches,
   not the deadline. The parent checks its deadline only between its own
   phases, so a DAG phase that started before the deadline ran every
   batch to the end.

These fixes were part of #3328's review cycle. They moved here so each
PR stays under the 600-line budget.

## Changes in Detail

1. `llm/cancellation.clj`: `call-with-cancel-signal` ORs the enclosing
   `*cancel-requested?*` with the new check, when one is bound.
2. `workflow/dag_sub_workflow.clj`: `task-sub-opts` adds
   `:run-time-limit` from the parent context's `:execution/time-limit`.
3. `workflow/dag_loop.clj`: new `timed-out-dag-result` (the finalized
   DAG, `:success? false`, the timeout anomaly). `execute-dag-loop` takes
   that path when a batch is ready and the deadline has passed.
   `await-launch-clearance!` takes an `expired?` check and ends the
   pause wait when it is true.
4. `config/workflow/messages/en-US.edn`: `:status/pipeline-timeout` now
   says the runs a governed run starts stop at its deadline too.

A DAG task's run still runs in a local worktree, not a capsule, because
`task-sub-opts` passes no `:execution-mode`. That is unchanged here: the
child's deadline bounds its phases and LLM calls, and a worktree has no
keep-alive to bound.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.llm.cancellation-test` (new): an enclosing check that
   is true cancels the inner call, the inner check cancels on its own,
   neither cancels nothing, and a future the inner call starts sees
   both.
2. `ai.miniforge.workflow.run-deadline-inheritance-test` (new): a child
   keeps its parent's earlier deadline, its own earlier one wins, a
   child started after the deadline has no time left, a DAG task's opts
   carry the limit, a governed child's capsule gets the parent's
   deadline, a child acquired after the deadline launches nothing, the
   DAG starts no batch past the deadline, and a paused DAG past its
   deadline launches nothing.
3. `stop-signal-test`: the DAG pause wait still ends on a cancel.
4. The tests #3328 lists still pass.
5. Mutants, each a replaced function: the nested check replacing the
   enclosing one, `task-sub-opts` dropping the limit,
   `with-run-time-limit` ignoring an inherited deadline, and the DAG
   pause wait ignoring the deadline. Each must be caught.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Result on this branch, after the merges with #3332 and main's #3326:
50 namespaces ran 494 tests and 1783 assertions, with 0 failures and 0
errors. They are #3328's 47, the new `run-deadline-inheritance-test` and
`llm.cancellation-test`, and `llm.stream-process-cleanup-test`. All 8
mutants were caught: the four above, and four of #3328's, which still
hold here. Each new test took under 1 ms. Three existing `stop-signal-test` cases take 200 to
430 ms; this PR changes only their call to `await-launch-clearance!`.

## Deployment Plan

None. Merge in order, back to back: #3332, #3328, this PR, then #3339.

## Related Issues/PRs

1. #3328, this PR's base: a governed run's deadline.
2. #3332, #3328's base: the OCI capsule stops itself by its deadline.
3. #3339 (`fix/cli-sandbox-deadline`), stacked on this PR: the
   `mf run --sandbox` capsule gets the run's deadline.
4. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Timeout reported as data: the DAG's `:anomalies.executor/timeout`
      error, the run's `:pipeline-timeout` error, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests are under the components' `test` directories, each well
      under 100 ms
