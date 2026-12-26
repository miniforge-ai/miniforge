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
   default `:governed-time-limit-seconds`, 21600 (6 hours). An earlier
   deadline already in the run's opts is kept. defaults.edn is checked
   against `runner-defaults-resource/defaults-schema` as it loads, and a limit
   that is not a positive whole number of seconds fails the load.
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
   error's `:timeout/cause`. An acquisition that returns after the
   deadline fails the run the same way, and the run releases what it
   acquired. The run's output and checkpoint record its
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

Copilot's fourth review found two more:

1. A phase step that threw after the deadline skipped the deadline
   check (thread 5054461261). The caller's `:on-phase-complete`
   callback, which `execution-step/execute-entered` does not guard, is
   one such step. `runner-execution-boundary/crashed` recorded only
   `:pipeline-exception`. It now fails a run whose deadline has passed
   with its timeout: the `:pipeline-exception` error stays in
   `:execution/errors`, before the `:pipeline-timeout` error, which
   names it as `:timeout/cause`. A fatal error still propagates first.
   A stopped run keeps its existing handling and is not reported as a
   timeout.
2. Building the executor registry and selecting its executor run
   `<runtime> info` probes with a fixed 5 s timeout each, before the
   deadline reaches env-config (thread 5054461228). The auto-probe tries
   Podman, then Docker, and `select-executor` probes the winner again,
   so about 15 s per acquisition. `with-probe-deadline` now puts a
   governed run's deadline in the registry's `:docker` config. PR #3364,
   off main, makes the probes honour it: each probe's timeout is cut to
   the time left, and none runs after the deadline. It is a
   dag-executor change. `descriptor.clj` and `selector.clj` were over
   stratum-lint's layer limit on main, so any change to them needs a
   namespace split, which is why it is its own PR.

Copilot's fifth review, an overview with no inline threads, raised two
concerns:

1. A run that completes with warnings as its deadline passes was
   reported as a timeout failure. A DAG phase that could not combine an
   earlier attempt's task output (`execution-dag/record-combined-unavailable`)
   sets `:execution/completed-with-warnings?`, and once the last phase
   completes, `ctx/sync-machine-projections` gives the run the status
   `:completed-with-warnings`. `execute-single-iteration` counted only
   `:completed` as complete, so a deadline that passed during that phase
   sent the run to `handle-pipeline-timeout`, and the completed run ended
   `:failed`. It now counts both statuses as complete.
   `phase/succeeded?` does not fit: it reads `:completed` only. The same
   check decides whether a stop during the phase is recorded. On main, a
   stop during a phase that completes the run with warnings added a
   `:dashboard-stop` error to the completed run;
   `ctx/transition-to-cancelled` kept its status. It now records nothing,
   as for a run completed without warnings. The timeout case is this
   PR's; the stop case was on main.
2. `environment/require-start!` throws `:anomalies.executor/acquisition-failed`
   on a pinned-start mismatch, so the run throws rather than returning a
   failed result. That is main's behaviour: main's `runner-preparation`
   calls it unguarded, and `acquire-environment`'s docstring says
   explicit acquisition refusals throw in either mode. This PR only skips
   the check when acquisition timed out, and changes nothing here.

Copilot's sixth review found one more (thread 5059057663). An
acquisition that returned after the deadline, with an environment or
nil, was taken as on time. The run then went on to build its context,
and could fail there with an input refusal, recorded as
`:initial-context-anomaly`, instead of its timeout.
`outcome/call-before-deadline` now checks the deadline after a normal
return too, and returns `[result timeout]`. `acquire-environment` merges
an environment acquired by then into opts', with the timeout, and skips
the start check, so the run fails with its timeout and still releases
the environment.

The seventh review found three more:

1. Thread 5059463923: `with-probe-deadline` gave the run's deadline to
   the registry's `:docker` slot only. `select-executor` tries
   `:kubernetes` first, and its `available?` ran `kubectl cluster-info`
   with no bound on the process. The `:kubernetes` slot now gets the
   deadline too. `kubernetes-client/cluster-info` takes the time left:
   with none left the cluster is unavailable and kubectl does not run,
   and otherwise kubectl is stopped by the deadline
   (`run-kubectl-bounded`). Without a deadline it runs as before.
2. Thread 5059463951: a run that acquires nothing (`:skip-environment?`,
   or a capsule acquired before the run) never checked its deadline
   before its context was built, so an input refusal could win over
   the timeout. That path now asks `outcome/call-before-deadline` too.
3. Thread 5059463966: a stop made during an acquisition that ended after
   the deadline was lost: the run was marked timed out before the first
   iteration could see the stop. `initial-context` now leaves out the
   timeout when the run is stopped, and the first iteration records the
   stop, which wins over a passed deadline there. The environment is
   still released.

The eighth review found two more:

1. Thread 5059839941: a deadline that passed during an iteration's
   checkpoint write, after its expiry check, reached the loop's guards
   first. With `:max-phases 1`, or a phase at its retry limit, the run
   failed `:max-phases-exceeded` or `:phase-retries-exhausted`, not with
   its timeout. `runner-loop/execute-pipeline-loop` now checks the
   deadline before the guards. A passed one gets one more iteration,
   which starts no phase and records the timeout, or a stop made by then.
2. Thread 5059839955: a run whose capsule came back after the deadline
   failed without that capsule in its context, so its evidence had no
   runtime class or image digest, and a resume kept its checkpoint's
   environment. `runner-preparation/environment-context`, the
   environment keys `assemble-initial-context` sets, now goes into the
   timed-out context too.

With the 6-hour default, `runner-defaults` names its fallback,
`default-governed-time-limit-seconds`, and the new
`runner-defaults-resource` checks defaults.edn against `defaults-schema`
as it loads. The schema was documented in the namespace and the EDN
header, and not checked. It reads with `config/load-config-resource`
and checks with `schema/explain`; neither component has a helper that
does both. It is a namespace of its own because the schema and the read
add two layers below `runner-defaults`' delay, which would then have
four (stratum-lint SL003 allows three).

Fixed in the stacked PRs:

1. #3338: a DAG task's run did not inherit its parent's deadline, and
   its LLM calls replaced the parent's cancel check with their own.
2. #3339: `mf run --sandbox` acquired its capsule before any limit
   existed, so that capsule ran `sleep infinity`.

The first version also held the dag-executor change. It moved to #3332.
The review fixes took the rest past the 600-line budget, so the nested
fixes moved to #3338 and the CLI fix, in another component, to #3339.

### Size

This PR is 1239 reportable lines against main, where PR #3332 has
merged, over the 600-line budget. Since the split, these commits added to it or changed it:

1. The fourth review, 100 lines: the crash path in
   `runner-execution-boundary`, with its `runner-time-limit-test` cases,
   and `runner-environment/with-probe-deadline`, with its
   `acquisition-deadline-test` case.
2. The third review, 121 lines: the retry backoff bound, the
   checkpointed limit and the resume's state, with their tests.
3. The CI fix, 17 lines: the project test no longer loads a brick test
   namespace.
4. The fifth review, 26 lines: a run completed with warnings stays
   completed, with its `runner-time-limit-test` cases.
5. The 6-hour default, 20 lines in its commit.
6. The rename of this PR's tests to the testing standard's names
   (`test-<behavior>`, and "given … → …" strings), 95 lines in its
   commit. It adds no behavior, and no lines against main, since the
   tests are new here.
7. The merge of PR #3332's branch, 4 lines: main's changes to lines this PR
   edits in `runner-preparation`.
8. The full-loop test of a run completed with warnings at its deadline,
   29 lines.
9. The sixth review, 63 lines: an acquisition that returns after the
   deadline, with its `runner-time-limit-test` cases.
10. The defaults check, 136 lines: `runner-defaults-resource`, the named
    fallback and `runner-defaults-test`'s cases. 17 of them are the
    schema leaving `runner-defaults`' docstring.
11. The seventh review, 205 lines in two commits: the Kubernetes probe, the run
    that acquires nothing, and a stop during acquisition, with their
    tests.
12. The eighth review, 110 lines in two commits, 84 against main: a
    deadline passed in a checkpoint write, and the environment of a run
    timed out before it starts, with their tests.

759 of the 1239 are tests, 414 of them in `runner-time-limit-test`.

The parts that stand alone are already split out: the worktree
executor as PR #3352, and the runtime probes as PR #3364. The rest
cannot move. None of it can go to PR #3332: it is workflow code, and
it uses this PR's `runner-time-limit` and
`outcome/handle-pipeline-timeout`. The crash path is this PR's own
timeout path: when a capsule's keep-alive ends at the deadline, the
phase's exec throws, and without it the run reports
`:pipeline-exception`, not its timeout. The third review's fixes
correct this PR's limit logic, and belong with the code they fix.
Only the probe deadlines, `with-probe-deadline` and the Kubernetes
check, about 100 lines, could go to a new stacked PR, which would leave
this one about 1139 and add a PR and a re-merge of PRs #3338 and #3339. The defaults check could also move to
a PR of its own, about 136 lines, which would leave this one about
1103, still over the budget.

MINIFORGE_PR_BUDGET_OVERRIDE: thirteen review fixes and the defaults check, each kept with its tests and code; the rename
adds no behavior

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/runner_time_limit.clj` (new) | `with-run-time-limit` adds `:run-time-limit {:time-limit-ms :deadline-ms}` to a governed run's opts, keeping an earlier deadline already there. `expired?`, `deadline-passed?` and `limit-seconds` read it. `bound-wait-ms` cuts a wait to the time left. |
| `workflow/runner_defaults.clj`, `config/workflow/runner/defaults.edn` | `:governed-time-limit-seconds 21600`, 6 hours; `default-governed-time-limit-seconds` is the fallback when the file leaves the key out. |
| `workflow/runner_defaults_resource.clj` (new) | `read-defaults` reads defaults.edn and checks it against `defaults-schema`, where the limit is a positive int. A value that fails it throws an `:invalid-input` anomaly with the catalog text `:runner/defaults-invalid`. The schema was in `runner-defaults`' docstring and the EDN header. |
| `workflow/runner_preparation.clj` | `acquire-environment` computes the limit before acquisition, on both the acquiring and the pre-acquired path, and passes `:deadline-ms` to acquisition (`outcome/capsule-deadline-ms`). It wraps acquisition in `outcome/call-before-deadline`, and a timeout there goes into opts' as `:execution/timed-out-before-start`, with any environment acquired by then merged in for release. The context gets `:execution/time-limit`. A run that acquires nothing checks its deadline the same way. `resumed-or-new-context`, the restored or new context, and `environment-context`, its executor, environment id and metadata, are shared with `runner-session`. |
| `workflow/runner_session.clj` | `initial-context` fails a run whose opts carry `:execution/timed-out-before-start` with `handle-pipeline-timeout`, so it ends like any other timed-out run. That context is a resume's restored one, or a new one (`preparation/resumed-or-new-context`). It carries the requested `:execution/mode` and the `:execution/time-limit`, the keys `build-initial-context` sets. It also takes the environment (`preparation/environment-context`), so its evidence names a capsule acquired by then. A run stopped by then gets that context without the timeout, so its first iteration records the stop. |
| `workflow/runner_loop.clj` | `execute-pipeline-loop` checks the deadline before its phase-count and retry guards. A passed one gets one more iteration, which records the timeout or a stop. |
| `workflow/runner_phase_step.clj` | `apply-backoff-if-retrying!` cuts the retry backoff to the time left (`time-limit/bound-wait-ms`). |
| `workflow/checkpoint_store_records.clj` | `:execution/time-limit` joins `persisted-execution-keys`. |
| `workflow/runner_environment.clj` | `acquire-execution-environment!` puts `:deadline-ms` in a governed run's env-config, and in its registry's `:docker` and `:kubernetes` configs for the probes that select the executor (`with-probe-deadline`). A worktree gets none. |
| `dag-executor/.../kubernetes_client.clj`, `kubernetes.clj` | `cluster-info` takes the time left before the run's deadline: none left is unavailable, without running kubectl; otherwise kubectl is stopped by then. `available?` passes it from the executor's config. |
| `workflow/runner_execution_boundary.clj` | `crashed` fails a run that threw after its deadline with its timeout, keeping the exception as an earlier error and as `:timeout/cause`, unless the run is stopped or the error is fatal. |
| `workflow/runner_iteration.clj` | `execute-single-iteration` starts no phase once the deadline has passed. After a phase it fails the run on a passed deadline, unless the phase completed the run or a stop was recorded. A stop wins over a timeout. The cancel check for the phase's LLM calls is also true once the deadline passes. `await-resume!` ends on a passed deadline. |
| `workflow/runner_outcome.clj` | `handle-pipeline-timeout`; `timeout-anomaly`; `capsule-deadline-ms`, which throws the timeout when the deadline has passed; `call-before-deadline`, which returns `[result nil]`, or `[result timeout]` when the deadline passed before or during the call: result is what the call returned after the deadline, or nil when it threw, with an acquisition failure's category as `:timeout/cause`. `pipeline-failure` gains an arity that adds keys to the execution error. |
| `config/workflow/messages/en-US.edn` | `:status/pipeline-timeout`. |
| `config/workflow/messages/system.edn` | `:runner/defaults-invalid`. |
| `projects/miniforge/test/.../acquisition_deadline_test.clj` (new) | `run-pipeline` with a deadline that passes in acquisition, with an `:on-phase-complete` that throws after the deadline, with a stop during an acquisition that ends after the deadline, with a run that acquires nothing past its deadline on input a phase refuses, and with a capsule returned after the deadline. |

Why the per-iteration check and not the earlier branch's future and
deref: a deref that times out leaves the pipeline thread running against
a capsule the runner then releases. Here the work ends on its own. The
capsule stops by the deadline, which ends every command in it. LLM calls
see the deadline, and the runner starts no phase after it.

### Behaviour changes

1. A governed run of any shipped workflow now fails after 6 hours,
   because none of them sets `:max-total-time-seconds`. The only override
   in this PR is that workflow config key. #3339 adds `mf run --max-time`,
   which sets the limit of one run.
2. A defaults.edn value that fails `defaults-schema` now fails the first
   read of the runner defaults with an `:invalid-input` anomaly naming
   the key. Before, the file was read unchecked.
3. A timed-out run ends `:failed`, not `:cancelled`.
4. An agent call still running at the deadline is killed. Inside the
   phase it reports as a cancelled LLM call. The run's errors then end
   with the `:pipeline-timeout` error.
5. A phase that runs no LLM call, such as a long test command, runs until
   the capsule stops itself at the deadline. Its command then fails and
   the run times out after that phase.
6. A run whose deadline passes before or during acquisition is returned
   `:failed` with the `:pipeline-timeout` error. Before this PR every
   acquisition failure threw out of `run-pipeline`, and one before the
   deadline still does. A run stopped during that acquisition ends
   `:cancelled` instead, with the stop recorded.
7. A resumed governed run acquires a new capsule and gets a new, full
   limit from the time it resumes, not what was left of the original.
   Its checkpoint records the original limit and deadline, but a resume
   takes `:execution/time-limit` from its own opts. A local resume has
   none unless a parent run passes one. This is the current behaviour,
   pinned by `test-a-checkpoint-records-the-runs-limit`. Whether a
   resume should keep the original deadline is an open design question
   for the operator.
8. `:max-total-time-seconds` applies only to governed runs. Local runs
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
   config, not from the run's deadline: `activeDeadlineSeconds` is
   `:resources/timeout-seconds`, 3600 by default. So a 6-hour governed
   run on Kubernetes was cut at 1 hour, when its Job is stopped. PR
   #3370, merged and in this branch from main, makes the packaged 3600
   apply only to a run with no deadline. An executor `:resources/timeout-seconds` that an
   operator sets still caps the Job. The runner's deadline applies to a
   Kubernetes run too.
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
5. The runtime probes get the deadline in their config, but only
   PR #3364 makes them honour it. Without it, each probe keeps its 5 s.
6. A run that throws is failed on the context its pipeline loop started
   from, not the last iteration's, as before this PR. That holds for the
   timeout from item 1 of the fourth review too.

### Bounds left on purpose

A sweep of every blocking call between a run's start and its last
deadline check found these, which this PR leaves as they are:

1. Release and cleanup after the run (`runner-terminal/finalize!`,
   `runner-cleanup/post-workflow-cleanup!`) run past the deadline: the
   OCI capsule's stop and removal, up to 120 s each, the host worktree's
   removal, the terminal checkpoint and the caller's
   `:observe-signal-fn`. Cutting them short would leave the capsule or
   worktree behind.
2. Checkpoint writes during the run wait up to 10 s for the store's
   lock, and event publishing holds the stream's monitor. A configured
   fleet sink's POST waits up to 10 s. These record the run, so they are
   not cut.
3. The caller's `:on-phase-start` and `:on-phase-complete` callbacks
   are the caller's code and are not bounded. One that throws after the
   deadline now gives the timeout.
4. Local git on the governed path (`git --version` when the worktree
   executor checks its availability, `git rev-parse HEAD` for the
   environment record, and `git worktree remove` when a capsule attach
   fails) is not bounded. It runs no hook and uses no network.

The other gaps the sweep found are fixed in the PRs that own the code:
the runtime probes (PR #3364), worktree provisioning (PR #3352), DAG
tasks' test-run slot and host merge git (PR #3338), the `mf run
--sandbox` image build (PR #3339), the HTTP backend's wait for a reply
(`fix/llm-http-cancel`, off main), and the Kubernetes capsule's
deadline (`fix/kubernetes-run-deadline`, off main).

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
   deadline, a run completed (with or without warnings) as the deadline
   passes, a stop during a phase that completes the run with warnings,
   stop over timeout, and a local run with no deadline. Also: a retry backoff cut to the time left, a governed
   run's host worktree given the deadline, and a checkpoint that records
   the limit while a resume takes its own. Also: the registry config
   carries the deadline, and a pipeline that throws after the deadline
   gives the timeout with the exception kept, while one that throws
   before it, one under a stopped run, and a fatal error do not. Also:
   a deadline passed in a checkpoint write ends the loop with the
   timeout, not a phase-count or retry guard, and a stop made then wins.
2. `ai.miniforge.workflow.acquisition-deadline-test` (new, under
   `projects/miniforge/test`, because it runs `run-pipeline` and takes
   over 100 ms): the run ends `:failed` with the timeout, no phase
   starts, its output says `:governed` and its context carries the
   limit, and a second run of the same id takes the owner lock. A
   second test resumes a local run whose deadline has already passed:
   it fails with its timeout under the same run id, and its checkpoint
   keeps the saved artifacts, acting identity and phase results. A third
   runs a pipeline whose `:on-phase-complete` throws after the deadline:
   the run fails with its timeout, the `:pipeline-exception` error kept.
   A fourth stops the run during an acquisition that ends after the
   deadline, with an environment and with none: the run ends
   `:cancelled` with the stop recorded, no timeout and no phase, and the
   environment is released. A fifth runs with `:skip-environment?` past
   its deadline, on input its phase refuses: it fails with its timeout,
   not the refusal. A sixth gets its capsule back after the deadline:
   the run fails with its timeout, its evidence names the capsule's
   runtime class and image digest, and the capsule is released.
3. `ai.miniforge.dag-executor.kubernetes-run-deadline-test`: the
   availability check with no time left (unavailable, kubectl not run),
   with time left (kubectl bounded by it) and with no deadline, and an
   executor created past its run's deadline.
4. Existing `runner-iteration-control-test`, `runner-preparation-test`,
   `runner-environment-*` and CLI run tests pass.
5. Mutants, each a replaced function, run against the new tests:
   `capsule-deadline-ms` without the refusal, `call-before-deadline`
   without the conversion, `runner-session` ignoring the timeout in
   opts, `runner-session` failing it without the mode and limit,
   `await-resume!` ignoring the deadline, `with-run-time-limit`
   ignoring an inherited limit, `bound-wait-ms` returning the whole wait,
   `persisted-execution-keys` without `:execution/time-limit`,
   `resumed-or-new-context` always making a new context, and
   `with-probe-deadline` returning the config unchanged. Five source
   mutants also run: `initial-context` back on `create-context`, the
   host worktree's config without `:deadline-ms`, the backoff without
   the cut, `crashed` without the timeout branch, and `crashed` turning
   a stopped run's throw into a timeout. A sixth, for the fifth review,
   puts back `(= :completed ...)` as the only complete status. Each must
   be caught.
6. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Result on this branch at the fourth review's fix: 48 namespaces ran
506 tests and 1831 assertions, with 0 failures and 0 errors. They are
the runner, runner-environment, runner-iteration, preparation, DAG,
resume, stop-signal, trigger and time-limit tests in `workflow`, the
`workflow-runner` and `run` command tests in `cli`, the OCI CLI and
image tests in `dag-executor`, and the new project tests. All 10
mutants were caught, and so were the five source mutants (2, 1, 2, 5
and 1 failed assertions). Each test in `runner-time-limit-test` took 3
ms or less. The three project tests took 119, 80 and 77 ms.

CI's project tests failed at c5df67302, with two errors in
`acquisition-deadline-test`. Its fixture,
`phase-test-support/with-workflow-phase-test-support`, loads the
namespaces `config/phase/workflow-test-support-namespaces.edn` lists,
and one of them, `ai.miniforge.phase.loader-support`, is in
`components/phase/test`, which the project's test classpath does not
include. It passed locally because that run's classpath had every
brick's test directory. The test now registers its one phase itself and
takes its checkpoint root from this project's `checkpoint-root-support`,
so it loads no brick test namespace. Run as CI runs it,
`clojure -M:test:integration` in `projects/miniforge`, 212 namespaces:
1128 tests and 14918 assertions, 0 failures, 0 errors. Main's CI at
3134083dc ran 1125 tests, and this PR's at c5df67302 ran 1127, two of
them with errors.

After the fifth review's fix: `runner-time-limit-test`,
`runner-iteration-test`, `runner-iteration-control-test`,
`stop-signal-test` and `acquisition-deadline-test`, 44 tests and 140
assertions, 0 failures, 0 errors. The changed and new time-limit tests
take 3 ms or less. The source mutant that puts back `(= :completed ...)`
fails 3 assertions.

After the 6-hour default: `runner-time-limit-test` and
`acquisition-deadline-test`, 22 tests and 88 assertions, 0 failures, 0
errors.
`test-a-governed-run-takes-its-workflow-limit-else-the-runner-default`
takes under 1 ms. The mutant that sets defaults.edn's
:governed-time-limit-seconds back to 3600 fails 1 assertion. clj-kondo:
0 errors, 0 warnings; `bb lint:stratum-files` passes on the changed
files.

After the merge of #3332's head b8899537a0, which brings main's #3388
and #3370:
`test-a-run-completed-with-warnings-at-its-deadline-ends-the-loop` (new,
in #3388's `runner-completed-with-warnings-test`, under
`projects/miniforge/test` since it runs the loop and its checkpoint
writes) runs the whole pipeline loop for a governed run whose last phase
completes it with warnings as its deadline passes. The run ends
`:completed-with-warnings`, its only error is the warning, and its phase
ran once. `runner-completed-with-warnings-test`, `runner-time-limit-test`,
`acquisition-deadline-test` and `runner-phase-step-test`: 25 tests and 98
assertions, 0 failures, 0 errors; the new test takes 503 ms. The mutant
that takes `:completed-with-warnings` out of
`runner-outcome/terminal-state?` fails 2 assertions in the new test (the
status and the errors) and 2 in #3388's.

After the sixth review's fix and the defaults check:
`runner-defaults-test` and `runner-time-limit-test`, 29 tests and 106
assertions, 0 failures, 0 errors. Warm, best of three, every test takes
7.4 ms or less; the new ones 4.3 ms or less. Six source mutants, each
caught: the schema taking any int as the limit (6 failed assertions),
`read-defaults` skipping the check (15), the getter falling back to one
hour (1), `call-before-deadline` trusting a late return (2),
`acquire-environment` dropping the timeout when it acquired something
(1), and checking the start after a timeout (1).

After the seventh review's fixes: `runner-time-limit-test`,
`runner-defaults-test`, `runner-preparation-test`, `stop-signal-test`,
`input-refusal-test`, `kubernetes-run-deadline-test` and
`kubernetes-job-creation-test` pass, 3 runs of 3. The new brick tests
take 12.3 ms or less warm, best of three. In `projects/miniforge`,
`acquisition-deadline-test` and `runner-completed-with-warnings-test`
pass; the stop test takes 233 ms and the run without an environment
71 ms. Six source mutants, each caught: the probe deadline given to
`:docker` only (1 failed assertion), `cluster-info` without the expiry
check (5), `cluster-info` ignoring the time left (2), the executor
giving `cluster-info` no deadline (2), the run that acquires nothing
skipping the deadline (1 in the brick tests, 2 in the project test),
and `initial-context` ignoring the stop (5).

After the eighth review's fixes: the same brick tests, with
`runner-pipeline-test`, `runner-extended-test`, `resume-restore-test`,
`runner-test` and the `runner-environment` tests, pass, 3 runs of 3.
The new loop test takes 6.8 ms warm, best of three, and the
`environment-context` test under 3 ms. In `projects/miniforge`,
`acquisition-deadline-test` and `runner-completed-with-warnings-test`
pass; the late-capsule test takes 353 ms. Five source mutants, each
caught: the loop without the deadline check before its guards (6
failed assertions), the loop timing out without the iteration, so a
stop loses (4), environment metadata preferring the checkpoint's (1),
`environment-context` dropping the executor (5), and the timed-out
context without the environment (2, in the project test).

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
5. PR #3364 (`fix/runtime-probe-deadline`), off main: the runtime
   probes end by the deadline this PR puts in the registry config.
6. PR #506, closed unmerged: the earlier attempt on
   `feat/n11-artifact-export-timeout`.
7. `work/done/capsule-timeout-enforcement.spec.edn`: the earlier plan.
8. N11 §2.2 and §5.3; N11 §12 N11.CP.2 (time bounds).
9. PR #3370 (`fix/kubernetes-run-deadline`), merged: the Kubernetes
   Job's deadline follows the run's (Known limits, item 2).
10. PR #3388 (`fix/terminal-state-completed-with-warnings`), merged: the
    pipeline loop ends a run completed with warnings. This branch has it
    from main.

## Checklist

- [x] Apache 2.0 header on the new sources
- [x] Timeout reported as data: execution error, `:timeout` anomaly,
      `:anomalies.executor/timeout` category, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New component tests each take under 100 ms; the `run-pipeline`
      test is a project test
