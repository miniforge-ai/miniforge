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
3. The DAG loop starts no new batch once the deadline has passed and
   tasks are still undone. The DAG ends with `:success? false` and an
   `:anomalies.executor/timeout` error, the tasks it did not reach stay
   unreached, and the warning `:dag/deadline-passed` is logged. A DAG
   paused past its deadline leaves the pause wait and takes the same
   path.
4. A rate-limit cooldown is cut to the time left, and a batch that ends
   past the deadline skips rate-limit recovery, so the DAG reaches the
   timeout path instead of sleeping or pausing.
5. A task's verify waits for a shared test-run slot only until the
   deadline, runs no tests once it has passed, and gives its test
   command at most the time left.
6. A multi-parent task's merge stops its host git at the deadline.
7. A direct HTTP backend call (an API-key provider) stops waiting for
   its reply when the run is cancelled or passes its deadline.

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

### Review fixes

Copilot's review of this PR found three gaps in the DAG loop:

1. A rate-limit cooldown, up to 30 minutes, slept through
   `with-stop-aware-wait`, which ends only on a stop (thread
   5053715175). `with-stop-aware-wait` now takes the context and cuts
   each wait to the time left (`time-limit/bound-wait-ms`).
2. A task that failed at the deadline failed its dependents, so no task
   was ready, and the deadline branch, which needed a ready task, was
   skipped (thread 5053715193). The DAG returned a plain failure without
   the timeout. The branch now runs while any task is undone.
3. Rate-limit recovery ran before the next iteration's deadline check
   (thread 5054049068). A batch that ended past the deadline could
   sleep out a cooldown or pause the run. Recovery is now skipped past
   the deadline, as it is for a stop, and a deadline that passes during
   the cooldown or the decision wins over the decision.

### The deadline sweep

A sweep of every blocking call between a run's start and its last
deadline check found four more gaps in code this PR owns:

1. `verify/acquire-test-run-slot!` waited for a DAG's shared test-run
   slot with `Semaphore.acquire`, with no bound. It checked only for a
   stop.
2. A DAG task's run is a local run, so its verify runs the test command
   on the host with the 30-minute default timeout, not cut by the
   deadline.
3. `dag-merge-git/run-git`, which every merge step uses, ran host git
   with `clojure.java.shell/sh`, with no bound. The resolution loop's
   own copy did the same for its `git commit`.
4. `http-backend/http-post-request` dereffed http-kit's response with
   no bound but the 600 s idle timeout, and checked no cancel.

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
   `:dag.merge/git-deadline-passed` and `:dag.merge/git-stopped` are
   new.
5. `workflow/dag_loop.clj`, review fixes: `with-stop-aware-wait` takes
   the context and cuts the wait (`bound-wait-ms`); the deadline branch
   runs while any task is undone; recovery is skipped past the deadline;
   the deadline wins over a recovery decision.
6. `phase_software_factory/run_control.clj`: `run-deadline-ms` and
   `time-left-ms` read the run's `:execution/time-limit`.
7. `phase_software_factory/verify.clj`: `acquire-test-run-slot!` waits
   with `tryAcquire` for the time left, and `with-test-run-slot` takes
   that time and returns a `:deadline-passed?` result when the deadline
   ends the wait. `unless-run-ended`, formerly `unless-run-stopped`,
   runs no tests past the deadline and cuts the test timeout to the time
   left as the tests start (`bounded-test-timeout`).
   `:verify/deadline-passed` and `:verify/deadline-passed-waiting` are
   new catalog text. The component now lists `clock` in its deps.
8. `workflow/dag_merge_git.clj`: `*deadline-ms*`, bound by
   `dag-sub-workflow/merge-parents` from the run's time limit. With it
   bound, `run-git` runs git through `subprocess/run-bounded` with the
   time left, and not at all once it has passed, returning exit -1.
   Without it, git runs as before. The workflow component now lists
   `subprocess` in its deps.
9. `workflow/merge_resolution.clj`: its private `run-git` copy is gone;
   it calls `dag-merge-git/run-git`.
10. `llm/.../http_backend.clj`: `await-response` polls the response
    every `[:stream :poll-interval-ms]` (250 ms) and ends when the run's
    cancel check, which includes the deadline, is true. The call then
    returns a `:timeout` anomaly with the catalog text
    `:http.system/run-cancelled`.

A DAG task's run still runs in a local worktree, not a capsule, because
`task-sub-opts` passes no `:execution-mode`. That is unchanged here: the
child's deadline bounds its phases, LLM calls and test command, and a
worktree has no keep-alive to bound.

### Bounds left on purpose

1. A merge's host git runs the repository's hooks, as local mode does
   by design. Only the time bound is added; the hooks are unchanged.
2. A stop does not end a merge's git step; the deadline does.
3. A nested run's own release, inside the DAG task's future, runs past
   the deadline: its capsule's stop and removal (up to 120 s each), its
   worktree's removal and its terminal checkpoint. The parent's timeout
   waits for it. It is cleanup, so it is not cut short.
4. An HTTP request the run stopped waiting for is not aborted: http-kit
   has no abort for a request in flight. It holds no thread and ends at
   the server's reply or the 600 s idle timeout.
5. `dag-monitor/monitor-dag-prs`, the `:pr-monitor` phase, polls for
   about 50 minutes and checks only for a stop. No shipped workflow
   includes that phase.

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
4. `run-deadline-inheritance-test` also covers the sweep's DAG fixes: a
   rate limit at the deadline does not pause the run, a cooldown ends
   at the deadline, and a task failing at the deadline gives the run's
   timeout.
5. `verify-test-run-slot-test`: the deadline ends a wait for a test-run
   slot, verify past the deadline runs no tests, and the test timeout
   is cut to the time left. The slot-wait test runs its waiter on its
   own thread with a bounded `deref`.
6. `dag-merge-deadline-integration-test` (new, under
   `projects/miniforge/test`: it runs real git): a merge's git ends at
   the deadline, and `merge-parents` binds the run's deadline.
7. `http-backend-cancel-integration-test` (new, under
   `projects/miniforge/test`: it serves HTTP on a socket): a server
   holds its reply mid-body, the run is cancelled after 300 ms, and
   the call returns the `:timeout` anomaly with the catalog text and
   `:reason :cancelled` in under 3 s.
8. The tests #3328 lists still pass.
9. Mutants, each a replaced function, and each must be caught: the
   nested check replacing the enclosing one, `task-sub-opts` dropping
   the limit, `with-run-time-limit` ignoring an inherited deadline, the
   DAG pause wait ignoring the deadline, the rate-limit cooldown not
   bounded, the test-slot wait ignoring the deadline, the test timeout
   not cut, merge git unbounded, and the HTTP wait ignoring the cancel.
10. Source mutants, each an edit to the source that is then restored:
    the DAG timeout needing a ready task, rate-limit recovery ignoring
    the deadline, the rate-limit decision ignoring it, verify running
    after the deadline, and `merge-parents` not binding it.
11. clj-kondo reports nothing on the changed files, and
    `bb lint:stratum-files` passes on them.

Result on this branch, after the merges with PR #3328's third-review
fixes, PR #3332 and main's PR #3326: 61 namespaces ran 601 tests and 2246 assertions,
with 0 failures and 0 errors. All 13 var mutants were caught: the nine
above and four of #3328's, which still hold here. All 5 source mutants
were caught, each failing 1 or 2 assertions, and each source file was
restored and checked with `cmp`. The new component tests take 34 ms or
less. The two new project tests take 327 ms (merge git) and 511 ms
(HTTP cancel).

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
