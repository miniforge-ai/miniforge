<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed run stops at its deadline

## Overview

N11 §2.2 (Capsule Boundaries, **Time**) says a capsule MUST enforce the
task timeout from the runtime specification and MUST stop itself when
the timeout expires. On main, a governed run in the default OCI capsule
(Podman, Docker or nerdctl) has no wall-clock bound. This PR adds one
for a single run: the run started by `run-pipeline` and the capsule it
acquires. Nested runs, a DAG task's sub-workflow among them, are bounded
in the stacked PR #3338, and the capsule that `mf run --sandbox`
acquires before the run in #3339 (see Known limits). This PR is
stacked on #3332, which makes the OCI capsule stop itself by a deadline
it is given.

1. Before it acquires the capsule, the runner computes the run's
   deadline: the start time plus the workflow's
   `[:workflow/config :max-total-time-seconds]`, else the new runner
   default `:governed-time-limit-seconds`, 3600. That is N11 §5.3's
   default `:resources/timeout-seconds`. An earlier deadline already in
   the run's opts is kept.
2. The capsule is given the deadline as env-config `:deadline-ms`. Its
   executor turns it into the time left as the capsule launches
   (#3332). If the deadline has already passed, nothing is acquired and
   the run fails with its timeout (step 4).
3. The runner checks the deadline before and after each phase, and a
   phase's LLM calls treat it like a cancel. A paused run leaves its
   pause wait when the deadline passes. Once the deadline passes, the run
   fails. Its execution errors end with a `:pipeline-timeout` error,
   which carries a `:timeout` anomaly and the catalog text
   `:status/pipeline-timeout`. Its response chain records an
   `:anomalies.executor/timeout` failure.
4. A deadline that passes before or during acquisition fails the run the
   same way: `run-pipeline` returns it `:failed` with the
   `:pipeline-timeout` error and the response-chain entry, and no phase
   starts. An acquisition that failed after the deadline is named in the
   error's `:timeout/cause`. The run's output and checkpoint record its
   execution mode and limit, as for any other run. Acquisition cleanup
   is unchanged. With #3332, an OCI acquisition still running at the
   deadline is cancelled then.

Local runs are unchanged.

## Motivation

The branch `feat/n11-artifact-export-timeout` (PR #506, closed unmerged
on 2026-04-11) wrapped the runner loop in a future with a deadline.
Its closing comment deferred the runner change to a later refactor.
Only the Docker `--stop-timeout` part landed. Yet
`work/done/capsule-timeout-enforcement.spec.edn` lists the work as done.

What main had, checked on `github/main` at eaecd0414:

1. `runner_loop.clj` `execute-pipeline-loop` stops on iteration counts
   only: `max-phases` (50) and `max-consecutive-phase-retries` (3).
2. The workflow schema declares `[:workflow/config :max-total-time-seconds]`
   and phases declare `:budget :time-seconds`. No source code reads
   either. Only test workflows set the first.
3. The OCI capsule's main process was `sleep infinity`
   (`launch/build-launch-plan`). The container lived until the run
   released it.
4. The remaining bounds are per call: `execute!` 5 minutes, copy and
   release 2 minutes, and the agent CLI's `:max-total-ms` (30 minutes
   for the implementer). A run of many phases has no total bound.
5. The Kubernetes executor sets its Job's `activeDeadlineSeconds` from
   `:resources/timeout-seconds` (default 3600). That executor is opt-in.

### Review fixes

Copilot's first review and a security review found gaps in the first
version of this PR. Fixed here:

1. A paused run never reached the deadline check, so it held its
   run-owner lock and recorded no timeout (`await-resume!`).
2. The capsule got the whole limit at acquisition, so it outlived the
   run by however long the run took to reach the launch. It now gets the
   deadline, and its executor computes the time left at launch.
3. A deadline that passed during acquisition, such as during the
   capsule's workspace bootstrap, was reported as an acquisition failure.
   The run now fails with its timeout (Overview, step 4).

Copilot's second review found two more:

1. The run in step 4 was failed on a context without `:execution/mode`
   or `:execution/time-limit`, so its checkpoint lost the mode and its
   output reported `:evidence/execution-mode :local` for a governed run
   (thread 5053763388). That context now carries both, as
   `build-initial-context` sets them (`runner-session/initial-context`).
2. Acquisition kept its own 120 s timeout, so a deadline that fell
   inside it was recorded only when acquisition ended, and the run held
   its owner lock until then (thread 5053763364). #3332 now ends an OCI
   acquisition at the deadline, and this branch merges it.

Copilot's third review found four more:

1. A phase retry's backoff, up to 30 s, waited through
   `stop-signal/sleep!`, which ends only on a stop. A deadline that
   passed during it left the run asleep, holding its owner lock (thread
   5054056468). `apply-backoff-if-retrying!` now cuts the backoff to the
   time left (`time-limit/bound-wait-ms`), and the next iteration fails
   the run with its timeout.
2. A governed run provisions its host worktree before its capsule
   (`governed-environment/acquire!`), with the same env-config and so
   the same `:deadline-ms`. The worktree executor ignored it: the wait
   for its JVM-wide lock, `git worktree add` and the submodules ran to
   their end (thread 5054056496). PR #3352, off main, makes the
   executor honour it. It is a dag-executor change that stands alone,
   split out to keep this PR within budget. This PR passes the deadline,
   and a new test pins that the worktree is given it.
3. A checkpoint dropped the limit: `persisted-execution-keys`, the
   snapshot's allowlist, lacked `:execution/time-limit` (thread
   5054056515). It now has it, so step 4's claim holds. A resume still
   runs under the limit its own opts give it; see Behaviour changes,
   item 6.
4. A resume whose deadline passed before acquisition was failed on a new
   context from `create-context`, not on its checkpoint's, and
   `start/admit!` then checkpointed that context under the resumed run's
   id (thread 5054056540). The saved artifacts and acting identity were
   lost. `initial-context` now starts from
   `preparation/resumed-or-new-context`, the same context
   `build-initial-context` uses.

Fixed in the stacked PRs:

1. #3338: a DAG task's run did not inherit its parent's deadline, and
   its LLM calls replaced the parent's cancel check with their own.
2. #3339: `mf run --sandbox` acquired its capsule before any limit
   existed, so that capsule ran `sleep infinity`.

The first version also held the dag-executor change. It moved to #3332.
The review fixes took the rest past the 600-line budget, so the nested
fixes moved to #3338 and the CLI fix, in another component, to #3339.

### Size

This PR is 694 reportable lines against #3332, over the 600-line
budget. The third review's four fixes, each with its test, added 113.
388 of the 694 are tests, 294 of them in `runner-time-limit-test`. The
one part that stands alone, the worktree executor, is already split out
as PR #3352. What remains is one change, the runner's time limit, and
its review fixes: splitting further would separate a fix from the test
that pins it, or the limit from the code that enforces it.

MINIFORGE_PR_BUDGET_OVERRIDE: four review fixes and their tests

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/runner_time_limit.clj` (new) | `with-run-time-limit` adds `:run-time-limit {:time-limit-ms :deadline-ms}` to a governed run's opts, keeping an earlier deadline already there. `expired?`, `deadline-passed?` and `limit-seconds` read it. `bound-wait-ms` cuts a wait to the time left. |
| `workflow/runner_defaults.clj`, `config/workflow/runner/defaults.edn` | `:governed-time-limit-seconds 3600`. |
| `workflow/runner_preparation.clj` | `acquire-environment` computes the limit before acquisition, on both the acquiring and the pre-acquired path, and passes `:deadline-ms` to acquisition (`outcome/capsule-deadline-ms`). It wraps acquisition in `outcome/call-before-deadline`, and a timeout there goes into opts' as `:execution/timed-out-before-start`. The context gets `:execution/time-limit`. `resumed-or-new-context`, the restored or new context, is shared with `runner-session`. |
| `workflow/runner_session.clj` | `initial-context` fails a run whose opts carry `:execution/timed-out-before-start` with `handle-pipeline-timeout`, so it ends like any other timed-out run. That context is a resume's restored one, or a new one (`preparation/resumed-or-new-context`). It carries the requested `:execution/mode` and the `:execution/time-limit`, the keys `build-initial-context` sets. |
| `workflow/runner_phase_step.clj` | `apply-backoff-if-retrying!` cuts the retry backoff to the time left (`time-limit/bound-wait-ms`). |
| `workflow/checkpoint_store_records.clj` | `:execution/time-limit` joins `persisted-execution-keys`. |
| `workflow/runner_environment.clj` | `acquire-execution-environment!` puts `:deadline-ms` in a governed run's env-config. A worktree gets none. |
| `workflow/runner_iteration.clj` | `execute-single-iteration` starts no phase once the deadline has passed. After a phase it fails the run on a passed deadline, unless the phase completed the run or a stop was recorded. A stop wins over a timeout. The cancel check for the phase's LLM calls is also true once the deadline passes. `await-resume!` ends on a passed deadline. |
| `workflow/runner_outcome.clj` | `handle-pipeline-timeout`; `timeout-anomaly`; `capsule-deadline-ms`, which throws the timeout when the deadline has passed; `call-before-deadline`, which returns `[result nil]`, or `[nil timeout]` when the deadline passed before or during the call, with an acquisition failure's category as `:timeout/cause`. `pipeline-failure` gains an arity that adds keys to the execution error. |
| `config/workflow/messages/en-US.edn` | `:status/pipeline-timeout`. |
| `projects/miniforge/test/.../acquisition_deadline_test.clj` (new) | `run-pipeline` with a deadline that passes in acquisition. |

Why the per-iteration check and not the earlier branch's future and
deref: a deref that times out leaves the pipeline thread running against
a capsule the runner then releases. Here the work ends on its own. The
capsule stops by the deadline, which ends every command in it. LLM calls
see the deadline, and the runner starts no phase after it.

### Behaviour changes

1. A governed run of any shipped workflow now fails after one hour,
   because none of them sets `:max-total-time-seconds`. The only override
   is that workflow config key. There is no CLI flag.
2. A timed-out run ends `:failed`, not `:cancelled`.
3. An agent call still running at the deadline is killed. Inside the
   phase it reports as a cancelled LLM call. The run's errors then end
   with the `:pipeline-timeout` error.
4. A phase that runs no LLM call, such as a long test command, runs until
   the capsule stops itself at the deadline. Its command then fails and
   the run times out after that phase.
5. A run whose deadline passes before or during acquisition is returned
   `:failed` with the `:pipeline-timeout` error. Before this PR every
   acquisition failure threw out of `run-pipeline`, and one before the
   deadline still does.
6. A resumed governed run acquires a new capsule and gets a new, full
   limit from the time it resumes, not what was left of the original.
   Its checkpoint records the original limit and deadline, but a resume
   takes `:execution/time-limit` from its own opts. A local resume has
   none unless a parent run passes one. This is the current behaviour,
   pinned by `a-checkpoint-records-the-runs-limit-test`. Whether a
   resume should keep the original deadline is an open design question
   for the operator.
7. `:max-total-time-seconds` applies only to governed runs. Local runs
   keep no wall-clock bound.

### Known limits

This PR alone bounds a single run. Read with it: #3338 and #3339.

1. Nested runs are not bounded here. A DAG phase runs each task as its
   own sub-workflow: `dag-loop/execute-dag-loop` calls
   `dag-sub-workflow/task-sub-opts`, which passes no `:run-time-limit`
   and no `:execution-mode`, and the task's `run-pipeline` then runs as a
   local run with no deadline. The parent checks its deadline only
   between its own phases, so a DAG phase that starts before the
   deadline runs its tasks to the end. The task's LLM calls also lose
   the parent's check: `llm/call-with-cancel-signal` in the task's
   `runner-iteration/execute-single-iteration` binds its own check in
   place of the one already bound. #3338 fixes both, and stops the DAG
   from starting a new batch after the deadline.
2. The Kubernetes capsule's own deadline still comes from its executor
   config, not from the run's deadline. The runner's deadline applies to
   a Kubernetes run too.
3. `mf run --sandbox` acquires its capsule in the CLI
   (`workflow-runner.sandbox/prepare-sandbox`), before `run-pipeline`
   computes the run's limit. That capsule still runs `sleep infinity`
   and lives until the CLI releases it. The run itself is bounded:
   `acquire-environment` computes the limit on the pre-acquired path
   too, and the runner checks it between phases. #3339 gives that
   capsule the run's deadline.
4. The host worktree a governed run provisions before its capsule is
   given the deadline, but on its own this PR does not make the worktree
   executor honour it. PR #3352 does. Without it, provisioning
   runs to its end, and the run then times out.

Main has no limit at all today, so this PR alone is an improvement for
nested runs too: the parent's capsule and its phases are bounded.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.workflow.runner-time-limit-test` (new): limit
   resolution, an earlier deadline already in the opts kept, deadline
   expiry, the deadline reaching acquisition and a
   governed capsule's env-config but not a worktree's, the context key,
   no phase after the deadline, a deadline passed during a phase
   (including the LLM cancel check), a paused run past its deadline, a
   capsule refused after the deadline, an acquisition failure after the
   deadline, a completed run, stop over timeout, and a local run with no
   deadline. Also: a retry backoff cut to the time left, a governed
   run's host worktree given the deadline, and a checkpoint that records
   the limit while a resume takes its own.
2. `ai.miniforge.workflow.acquisition-deadline-test` (new, under
   `projects/miniforge/test`, because it runs `run-pipeline` and takes
   over 100 ms): the run ends `:failed` with the timeout, no phase
   starts, its output says `:governed` and its context carries the
   limit, and a second run of the same id takes the owner lock. A
   second test resumes a local run whose deadline has already passed:
   it fails with its timeout under the same run id, and its checkpoint
   keeps the saved artifacts, acting identity and phase results.
3. Existing `runner-iteration-control-test`, `runner-preparation-test`,
   `runner-environment-*` and CLI run tests pass.
4. Mutants, each a replaced function, run against the new tests:
   `capsule-deadline-ms` without the refusal, `call-before-deadline`
   without the conversion, `runner-session` ignoring the timeout in
   opts, `runner-session` failing it without the mode and limit,
   `await-resume!` ignoring the deadline, `with-run-time-limit`
   ignoring an inherited limit, `bound-wait-ms` returning the whole wait,
   `persisted-execution-keys` without `:execution/time-limit`, and
   `resumed-or-new-context` always making a new context. Three source
   mutants also run: `initial-context` back on `create-context`, the
   host worktree's config without `:deadline-ms`, and the backoff
   without the cut. Each must be caught.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Result on this branch, after merging #3332's head 2e977b3ad: 47
namespaces ran 482 tests and 1755 assertions, with 0 failures and 0
errors. They are the runner, runner-environment, runner-iteration,
preparation, DAG, resume, stop-signal and time-limit tests in
`workflow`, the `workflow-runner` and `run` command tests in `cli`, the
OCI CLI and image tests in `dag-executor`, and the new project test. All
9 mutants were caught, and so were the three source mutants (2, 1 and 2
failed assertions). Each test in `runner-time-limit-test` took 3 ms or
less. The two project tests took 443 and 274 ms.

No test starts a real capsule.

## Deployment Plan

None. The limit applies to governed runs started after this merges.
Merge in order, back to back: #3332, this PR, #3338, then #3339. PR #3352
is off main and merges cleanly with each of them (both it and #3332 add
keys to the dag-executor message catalog, in different places), so it
can merge before or after them.

## Related Issues/PRs

1. #3332 (`fix/oci-capsule-time-limit`), this PR's base: the capsule
   stops itself by its deadline.
2. #3338 (`fix/nested-run-deadline`), stacked on this PR: a DAG
   task's run keeps its parent's deadline.
3. #3339 (`fix/cli-sandbox-deadline`), stacked on #3338: the
   `mf run --sandbox` capsule gets the run's deadline.
4. PR #3352 (`fix/worktree-provision-deadline`), off main: the worktree
   executor ends provisioning by the deadline this PR passes it.
5. PR #506, closed unmerged: the earlier attempt on
   `feat/n11-artifact-export-timeout`.
6. `work/done/capsule-timeout-enforcement.spec.edn`: the earlier plan.
7. N11 §2.2 and §5.3; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Apache 2.0 header on the new sources
- [x] Timeout reported as data: execution error, `:timeout` anomaly,
      `:anomalies.executor/timeout` category, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New component tests each take under 100 ms; the `run-pipeline`
      test is a project test
