<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a nested run keeps its parent's deadline

## Overview

PR #3328, now merged, gives a governed run a deadline (N11 §2.2) and
bounds that run and its capsule. This PR bounds the runs it starts:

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

## Motivation

Copilot's first review of #3328 (thread 5053150810) and a security review
of the same head found that a parent's deadline did not reach the runs a
DAG phase starts. With #3328 alone:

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

Copilot's review of c273d40ab3 found two gaps this PR made, fixed here:

1. A deadline that passed during the rate-limit decision ended the run
   as a timeout, but `handle-rate-limit-in-batch` had already published
   `:dag/paused` and `:dag/resume-hint` for it (thread 5056761103). The
   handler now publishes neither once the deadline has passed, as for a
   stop, and returns the decision for the loop to end the run.
2. A merge stopped at the deadline skipped its cleanup's
   `git worktree remove --force` and `git worktree prune`, since
   `run-git` starts no git past the deadline. Its directory was deleted
   and its registration under `.git/worktrees` stayed (thread
   5056761125). The cleanup's git steps now run until the later of the
   run's deadline and `:merge-cleanup-grace-ms` from now.

It found two more gaps that are on main, where nothing in a DAG run has
a bound. `fix/nested-run-deadline-bounds`, stacked on this PR, fixes
them: the final `dag-combined-output/combine!` and `land!` run outside
the merge's deadline (thread 5056761050), and a local child's
acquisition gets no `:deadline-ms` (thread 5056761081).

Its review of 0d3103b8bf found two more, fixed here:

1. A paused DAG checked the deadline only between pause polls, so with
   the default 1 s poll it could wait up to a second past the deadline
   (thread 5061787294). `await-launch-clearance!` now cuts each poll's
   sleep to the time left (`bound-wait-ms`).
2. On the host, `run-tests!` waited up to 5 s for each of the two output
   readers after the test process exited, and up to 5 s for the process
   after a timeout. So verify could end up to 10 s past a timeout cut to
   the deadline (thread 5061787265). The two readers now share one 5 s
   window, and both waits end by the run's deadline, which verify passes
   as `:deadline-ms`.

### The deadline sweep

A sweep of every blocking call between a run's start and its last
deadline check found four more gaps. This PR fixes the first three. The
fourth is llm component code that needs nothing from this PR, so its
fix is its own PR off main, `fix/llm-http-cancel`:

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
   `await-launch-clearance!` takes the context, ends the pause wait
   once its deadline has passed, and cuts each poll's sleep to the time
   left.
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
   `:verify/deadline-passed`, `:verify/deadline-passed-waiting` and
   `:verify/deadline-passed-running` are new catalog text. The component now lists `clock` in its deps.
   `run-tests!` takes `:deadline-ms`, the run's deadline, from verify:
   `drains-settled?` gives the output readers one settle window between
   them, and `wait-before-deadline-ms` ends that window, the wait for
   the tests, and the wait for a timed-out process, by the deadline. A
   wait for the tests that the deadline cut below the timeout, and that
   ended, gives a `:deadline-passed?` result, not `:timed-out?`.
   `enter-verify` infers the host test command before the slot wait, so
   `unless-run-ended`'s deadline check comes after the inference.

Its review of b8184f098f found one more, fixed here. `run-git` gave git
the whole time left, and `run-bounded` then waited up to its 2 s grace
between SIGTERM and SIGKILL. So a git step that ignored SIGTERM ran up to
2 s past the deadline (thread 5062560080). The grace now comes out of the
time left: `:merge-git-stop-grace-ms`, 2000, or half the time left when
that is less. Git still gets SIGTERM before the deadline, and time to
remove its lock files, and SIGKILL at the deadline.

Its review of c723e4ebaa found four more, fixed here, and one gap on
main, below:

1. A verify that the deadline ended before its tests ran, in the wait
   for a slot or as they were to start, reported "Tests failed: 0
   failure(s), 1 error(s)": `verify-failure-message` did not know the
   `:deadline-passed?` result (thread 5063647781). It now gives that
   result's own message, as it does for a timeout.
2. Once a timeout passes, `run-bounded` waits up to its grace three
   times: after SIGTERM, after SIGKILL, and for the stopped tree's
   output. `run-git` reserved only the first. The other two are short
   for most processes, but a tree slow to die after SIGKILL, or a worker
   that floods the output pipe, can make each last its whole grace, so
   the call could return up to two graces past the deadline (thread
   5063647808). All three waits now come out of the time left, each at
   most a quarter of it.
3. `:merge-cleanup-grace-ms` took any int. At 0 or less, a merge past
   its deadline gave its cleanup no time, so both cleanup git steps were
   refused and the worktree stayed registered (thread 5063647841). The
   schema now takes only a positive whole number.
4. `test-a-timed-out-run-waits-no-later-than-its-deadline` force-stopped
   only the shell it started, which can leave the shell's `sleep`
   running (thread 5063647862). Its cleanup now uses
   `destroy-process-tree!`, which stops the children too.

A paused run's wait sleeps a whole `:pause-poll-interval-ms` between
deadline checks (thread 5063647825). That wait is #3328's
`await-resume!`, on main, and it holds a top-level run as well as a DAG
task's, so its fix is in `fix/nested-run-deadline-bounds` with the other
gaps on main.

Its overview of e97e8cdf93 found that the "Bounds left on purpose" item
on a merge's hooks did not match `run-git`. It now names the options
`run-git` gives git.

Its review of 6bac3ee1fc found one more, fixed here (thread
5068337198). `run-tests!` waited for the tests for the whole
`:timeout-ms`. `unless-run-ended` cuts that timeout to the time left as
the tests start, before the command is inferred and the process
started, so time spent there could carry the wait past the deadline.
That wait now ends by the deadline too (`wait-before-deadline-ms`), as
the later ones do. When the deadline is what stops the tests, the result
is a `:deadline-passed?` one (`:verify/deadline-passed-running`), as
verify's other deadline paths give, not a timeout of a `:timeout-ms` the
tests never ran for.

Its review of 4e396d5cac found the command inferred after the deadline
check (thread 5071490072). `unless-run-ended` checked the deadline, and
then `run-tests!` inferred the command and started the process, so a
deadline that passed while the command was inferred still started the
tests, which the zero-length wait then stopped. `enter-verify` now
infers the host test command before the slot wait and that check, so a
deadline that passes while it is inferred starts no tests. Between the
check and the start of the process, nothing reads a file.
8. `workflow/dag_merge_git.clj`: `*deadline-ms*`, bound by
   `dag-sub-workflow/merge-parents` from the run's time limit. With it
   bound, `run-git` runs git through `subprocess/run-bounded`, and not at
   all once it has passed, returning exit -1. Each of the stop's three
   waits (`stop-waits`: after SIGTERM, after SIGKILL, and for the
   output) gets `runner-defaults/merge-git-stop-grace-ms`, or a quarter
   of the time left when less, and all three come out of the time left,
   so the stop ends by the deadline.
   Without it, git runs as before. The workflow component now lists
   `subprocess` in its deps.
9. `workflow/merge_resolution.clj`: its private `run-git` copy is gone;
   it calls `dag-merge-git/run-git`.
10. `workflow/dag_rate_limit.clj`: `handle-rate-limit-in-batch` returns
    the decision without publishing `:dag/paused` or `:dag/resume-hint`
    once the run's deadline has passed (`time-limit/deadline-passed?`).
11. `workflow/dag_merge_git.clj`: new `cleanup-deadline-ms`, the later of
    the merge's deadline and the grace from now; nil without a deadline.
    `workflow/dag_merge_attempt.clj`: `cleanup-worktree!` binds
    `*deadline-ms*` to it for its git steps.
12. `config/workflow/runner/defaults.edn`: `:merge-cleanup-grace-ms`,
    10000. `runner-defaults/merge-cleanup-grace-ms` reads it, and
    `runner-defaults-resource/defaults-schema`, which #3328 checks at
    load, gives it as a positive whole number of milliseconds, since a
    cleanup with no time refuses its git steps.
    `:merge-git-stop-grace-ms`, 2000, read by
    `runner-defaults/merge-git-stop-grace-ms`; the schema gives it as a
    whole number of milliseconds, 0 or more.
13. `phase_software_factory/verify/output.clj`: `verify-failure-message`
    gives a `:deadline-passed?` result's own message, the deadline that
    ended the verify, not a count of failed tests.

A DAG task's run still runs in a local worktree, not a capsule, because
`task-sub-opts` passes no `:execution-mode`. That is unchanged here: the
child's deadline bounds its phases, LLM calls and test command, and a
worktree has no keep-alive to bound.

### Bounds left on purpose

1. A merge's host git keeps the options `run-git` gave it before this
   PR, `pr-lifecycle/hooks-disabled-git-args`, which turn off the hooks
   directory's hooks and the fsmonitor hook. Only the time bound is
   added.
2. A stop does not end a merge's git step; the deadline does.
3. A nested run's own release, inside the DAG task's future, runs past
   the deadline: its capsule's stop and removal (up to 120 s each), its
   worktree's removal and its terminal checkpoint. The parent's timeout
   waits for it. It is cleanup, so it is not cut short.
4. `dag-monitor/monitor-dag-prs`, the `:pr-monitor` phase, polls for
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
3. `stop-signal-test`: the DAG pause wait still ends on a cancel. Its
   test changes only an argument, so it keeps its name.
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
7. The tests #3328 lists still pass.
8. Mutants, each a replaced function, and each must be caught: the
   nested check replacing the enclosing one, `task-sub-opts` dropping
   the limit, `with-run-time-limit` ignoring an inherited deadline, the
   DAG pause wait ignoring the deadline, the rate-limit cooldown not
   bounded, the test-slot wait ignoring the deadline, the test timeout
   not cut, and merge git unbounded.
9. Source mutants, each an edit to the source that is then restored:
   the DAG timeout needing a ready task, rate-limit recovery ignoring
   the deadline, the rate-limit decision ignoring it, verify running
   after the deadline, and `merge-parents` not binding it.
10. clj-kondo reports nothing on the changed files, and
    `bb lint:stratum-files` passes on them.
11. `dag-rate-limit-test`,
    `test-a-pause-decided-past-the-deadline-publishes-no-pause-events`:
    the real decision, with a reset time added, publishes both pause
    events when it ends before the deadline, and neither when it moves
    the fake clock past the deadline.
12. `dag-merge-deadline-integration-test`,
    `test-a-merge-cleanup-past-the-deadline-removes-the-worktree-and-its-registration`:
    with a real worktree and a passed deadline, `cleanup-worktree!`
    removes the directory and its `.git/worktrees` entry.
13. Mutants for items 11 and 12: the handler without the deadline
    clause, `cleanup-worktree!` without its binding, and a grace of 0.

Results, before the test renames:

1. The 18 namespaces of the changed components' and project's deadline,
   merge, verify and DAG tests: 153 tests, 592 assertions, 0 failures,
   0 errors.
2. The 12 replaced-function mutants were each caught (1 to 10 failures
   or errors each), and so were the 5 source mutants (1 or 2 failures
   each).
3. The new tests take 33 ms or less each, except
   `test-merge-git-ends-at-the-deadline` (350 ms), which is under
   `projects/miniforge/test`.

The new tests were then renamed to `test-<behavior>`, with their
`testing` strings in the "given … → …" form (dewey 400). After the
rename, the four namespaces that hold them gave 22 tests, 71 assertions, 0 failures, 0 errors.

After the review of c273d40ab3: the 12 namespaces these fixes reach
(items 11 to 13 and the DAG, merge, deadline and runner tests around
them) gave 90 tests, 320 assertions, 0 failures, 0 errors. The pause
test takes 0 ms. The cleanup test, a project test, takes 164 ms. The
three mutants were each caught with 1 failure: the handler without the
deadline clause and the pause test; the cleanup unbound, and the grace
at 0, each with the cleanup test. clj-kondo: 0 errors, 0 warnings.
`bb lint:stratum-files` passes and changes no file.

The numbers in the two test namespaces this PR adds are then named
(dewey 400). `run-deadline-inheritance-test` gets `child-own-workflow`,
`child-own-limit-ms` and `late-start-ms`, and its cooldown test expects
`parent-limit`'s `:time-limit-ms`. `dag-merge-deadline-integration-test`
gets `ahead-ms`, `refused-within-ms`, `hang-deadline-ms`, `hang-seconds`,
`stopped-within-ms` and `run-deadline-ms`. Each value is unchanged. The
two namespaces ran 12 tests with 39 assertions, 0 failures and 0
errors. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`
passes and changes no file.

After the review of 0d3103b8bf:

1. `run-deadline-inheritance-test`, `dag-rate-limit-test`,
   `stop-signal-test` and the four verify namespaces it reaches
   (`verify-test-run-slot-test`, `verify-output-limit-test`,
   `verify-gate-validation-test`, `verify-failure-modes-test`) pass, 3
   runs of 3. The new pause test takes 54.9 ms warm, best of three.
2. In `projects/miniforge`, the new
   `verify-settle-deadline-integration-test` passes 3 runs of 3. Its
   tests wait on real processes and pipes: 302 ms, 307 ms and 2.0 s.
3. Each mutant was caught: the pause sleep not cut to the time left, 1
   failure; verify passing no deadline, 1; the settle window not cut to
   the deadline, 1; a window per reader, 1; the wait after a timeout not
   cut, 1. With each restored, 0 failures.
4. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

After the review of b8184f098f:

1. In `projects/miniforge`, `dag-merge-deadline-integration-test` passes
   3 runs of 3. Its two new tests wait on real git processes:
   `test-merge-git-that-ignores-sigterm-is-killed-by-the-deadline`, at 4 s
   and 400 ms left, takes 4.95 s, and
   `test-merge-git-gets-sigterm-and-time-to-clean-up-before-the-deadline`
   2.33 s. Each ends by its deadline plus `scheduling-slack-ms`, 1 s. The
   passed-deadline case now checks that `run-bounded` is never called,
   and a new case checks that `git --version` still runs with 1.5 s
   left, less than the grace.
2. `runner-defaults-test`'s new
   `test-a-merge-git-stop-grace-that-is-not-a-whole-number-of-ms-fails-the-load`
   takes 3.5 ms.
3. Each mutant was caught: the grace added past the deadline, 1 failure;
   SIGKILL at once after SIGTERM, 1; the grace not capped at half the
   time left, 2; git started past the deadline, 2; the schema taking any
   int, 2; the schema refusing 0, 1. With each restored, 0 failures.
4. The 23 brick and 7 project namespaces of the earlier runs pass, 3
   runs of 3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`
   passes and changes no file.

After the review of c723e4ebaa:

1. The new `dag-merge-git-test` checks the timeout and grace `run-git`
   gives `run-bounded` at 60 s, 4 s, 400 ms and 3 ms left, and takes
   0.2 ms. In `projects/miniforge`, `dag-merge-deadline-integration-test`
   passes 3 runs of 3 under the new cap: the SIGTERM-ignoring test, now
   at 8 s and 400 ms left, takes 4.65 s, and the SIGTERM-handler test
   2.35 s.
2. `test-a-merge-cleanup-grace-that-is-not-positive-fails-the-load`
   takes 2.4 ms, and
   `test-verify-whose-slot-wait-meets-the-deadline-reports-it` 33 ms.
3. Each mutant was caught: verify's failure message ignoring a passed
   deadline, 2 failures; the cleanup grace schema taking any int, 4;
   one grace reserved, as before, 4; two graces reserved, 4; the grace
   not capped at a quarter of the time left, 3; the stop's waits added
   past the deadline, 1; SIGKILL at once after SIGTERM, 1; git started
   past the deadline, 2. With each restored, 0 failures.
4. The 23 brick and 7 project namespaces of the earlier runs pass, 3
   runs of 3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files`
   passes. It moved `run-git-by` to Layer 1 and `run-git` to Layer 2,
   since `run-git-by` now reads `stop-waits`.

After the review of 6bac3ee1fc:

1. In `projects/miniforge`, `verify-settle-deadline-integration-test`'s
   new `test-a-run-whose-setup-took-time-waits-no-later-than-its-deadline`
   gives `run-tests!` a 5 s timeout with 300 ms left before the deadline,
   and checks that it returns within 2.5 s with a `:deadline-passed?`
   result, no `:timed-out?`, and the `:verify/deadline-passed-running`
   text. `test-a-timed-out-run-waits-no-later-than-its-deadline` now
   puts the deadline 500 ms after its 300 ms timeout, so the timeout, not
   the deadline, ends its wait for the tests. Warm, best of three, they take 304 ms and 811 ms. The
   namespace passes 3 runs of 3.
2. Each mutant was caught: a deadline that stops the tests reported as
   a timeout, 2 failures; the wait for the tests not cut to the
   deadline, 3; the wait after a timeout not cut,
   1. With each restored, 0 failures.
3. clj-kondo: 0 errors, 0 warnings. `bb lint:stratum-files` passes and
   changes no file.

After the review of 4e396d5cac:

1. `verify-test-run-slot-test`'s new
   `test-a-deadline-that-passes-while-the-command-is-inferred-runs-no-tests`
   gives verify a minute before the deadline and a command inference
   that moves the clock on two minutes. Verify runs no tests and reports
   `:verify/deadline-passed`. With no deadline, `run-tests!` gets the
   inferred command. It takes under 3 ms.
2. The mutant inferring the command in `run-tests!` again, after the
   check, fails it, 3 failures. Restored, 0 failures.
3. `verify-test-run-slot-test`, `verify-test`, `verify-interrupt-test`
   and `verify-failure-modes-test` pass 3 runs of 3. clj-kondo: 0
   errors, 0 warnings.

### Size

This PR is 1042 reportable lines against main, over the 600-line
budget. It was 1021 before the review of 4e396d5cac, whose fix and its
test add 21. It was 990 before the review of 6bac3ee1fc, whose fix, its
deadline result and their tests add 31. It was 912 before the review of c723e4ebaa, whose four fixes
and their tests add 78. It was 834 before the review of b8184f098f,
whose fix and its tests added 78. It was 698 before the review of 0d3103b8bf, whose two
fixes and their tests added 136. It was 554 before the review of c273d40ab3, whose
two fixes and their tests added 122, and naming the new tests' numbers
29. Each fix closes a gap in this PR's own deadline checks, so it stays
with the code it fixes. The two gaps that are on main went to
`fix/nested-run-deadline-bounds`.

MINIFORGE_PR_BUDGET_OVERRIDE: review fixes of gaps this PR made, their tests, named test values; main's gaps are stacked

## Deployment Plan

None. #3332 and #3328 are merged. Merge this PR, then #3434 and #3339,
which are stacked on it.

## Related Issues/PRs

1. #3328 (merged): a governed run's deadline.
2. #3332 (merged): the OCI capsule stops itself by its deadline.
3. #3339 (`fix/cli-sandbox-deadline`), stacked on this PR: the
   `mf run --sandbox` capsule gets the run's deadline.
4. #3434 (`fix/nested-run-deadline-bounds`), stacked on this PR: the final
   combine and landing, and a local child's acquisition, end by the
   deadline (threads 5056761050 and 5056761081).
5. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Timeout reported as data: the DAG's `:anomalies.executor/timeout`
      error, the run's `:pipeline-timeout` error, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests of 100 ms or more are under `projects/miniforge/test`;
      the rest take 33 ms or less, under the components' `test`
      directories
- [x] New tests are named `test-<behavior>`, with "given … → …"
      `testing` strings
