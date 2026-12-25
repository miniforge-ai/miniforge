<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a governed run stops at its time limit

## Overview

N11 §2.2 (Capsule Boundaries, **Time**) says a capsule MUST enforce the
task timeout from the runtime specification and MUST stop itself when
the timeout expires. On main, a governed run in the default OCI capsule
(Podman, Docker or nerdctl) has no wall-clock bound. This PR adds one:

1. Before it acquires the capsule, the runner computes the run's limit:
   the workflow's `[:workflow/config :max-total-time-seconds]`, else the
   new runner default `:governed-time-limit-seconds`, 3600. That is
   N11 §5.3's default `:resources/timeout-seconds`. The deadline is the
   start time plus the limit.
2. The capsule gets the limit as env-config `:time-limit-ms`. Its main
   process becomes `sleep <limit in seconds>` instead of `sleep infinity`.
   When that exits, the container stops and every command in it ends.
3. The runner checks the deadline before and after each phase, and a
   phase's LLM calls treat it like a cancel. Once the deadline passes,
   the run fails. Its execution errors end with a `:pipeline-timeout`
   error, which carries a `:timeout` anomaly and the catalog text
   `:status/pipeline-timeout`. Its response chain records an
   `:anomalies.executor/timeout` failure.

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
4. `container/create-container` set `--stop-timeout` from a plan's
   `:time-limit-ms`, but no production code set `:time-limit-ms`. That
   flag is also not a lifetime. It is the wait between SIGTERM and
   SIGKILL when something stops the container.
5. The remaining bounds are per call: `execute!` 5 minutes, copy and
   release 2 minutes, and the agent CLI's `:max-total-ms` (30 minutes
   for the implementer). A run of many phases has no total bound.
6. The Kubernetes executor sets its Job's `activeDeadlineSeconds` from
   `:resources/timeout-seconds` (default 3600). That executor is opt-in.

## Changes in Detail

| File | Change |
|------|--------|
| `dag-executor/.../oci_cli/launch.clj` | New private `keep-alive-command`: `["sleep" "<seconds, rounded up>"]` for a time limit, else `["sleep" "infinity"]`. `build-launch-plan` uses it for `:command`. |
| `dag-executor/.../oci_cli/container.clj` | `create-container` no longer derives `--stop-timeout` from `:time-limit-ms`. Docstrings say the plan's command carries the limit. |
| `dag-executor/.../oci_cli/process.clj` | `default-stop-timeout` docstring: it is the release's `stop -t` wait, no longer a floor for a derived value. |
| `workflow/runner_time_limit.clj` (new) | `with-run-time-limit` adds `:run-time-limit {:time-limit-ms :deadline-ms}` to a governed run's opts. `expired?`, `deadline-passed?` and `limit-seconds` read it. |
| `workflow/runner_defaults.clj`, `config/workflow/runner/defaults.edn` | `:governed-time-limit-seconds 3600`. |
| `workflow/runner_preparation.clj` | `acquire-environment` computes the limit before acquisition, on both the acquiring and the pre-acquired path, and passes `:time-limit-ms` to acquisition. The context gets `:execution/time-limit`. |
| `workflow/runner_environment.clj` | `acquire-execution-environment!` puts `:time-limit-ms` in the env-config the capsule executor receives. |
| `workflow/runner_iteration.clj` | `execute-single-iteration` starts no phase once the deadline has passed. After a phase it fails the run on a passed deadline, unless the phase completed the run or a stop was recorded. A stop wins over a timeout. The cancel check for the phase's LLM calls is also true once the deadline passes. |
| `workflow/runner_outcome.clj` | `handle-pipeline-timeout`. `pipeline-failure` gains an arity that adds keys to the execution error. |
| `config/workflow/messages/en-US.edn` | `:status/pipeline-timeout`. |

Why the per-iteration check and not the earlier branch's future and
deref: a deref that times out leaves the pipeline thread running against
a capsule the runner then releases. Here the work ends on its own. The
capsule stops at the limit, which ends every command in it. LLM calls see
the deadline, and the runner starts no phase after it.

Why remove the derived `--stop-timeout`: with a limit set it would
become `--stop-timeout 3600`. A plain `podman stop` of that capsule
would then wait an hour. `sleep` runs as PID 1, and PID 1 ignores
SIGTERM, so only the SIGKILL after that wait would end it. The release
already passes its own wait (`stop -t 5`).

### Behaviour changes

1. A governed run of any shipped workflow now fails after one hour,
   because none of them sets `:max-total-time-seconds`. The only override
   is that workflow config key. There is no CLI flag.
2. A timed-out run ends `:failed`, not `:cancelled`.
3. An agent call still running at the deadline is killed. Inside the
   phase it reports as a cancelled LLM call. The run's errors then end
   with the `:pipeline-timeout` error.
4. A phase that runs no LLM call, such as a long test command, runs until
   the capsule stops itself at the limit. Its command then fails and the
   run times out after that phase.
5. A resumed governed run acquires a new capsule and gets a new limit.
6. `:max-total-time-seconds` applies only to governed runs. Local runs
   keep no wall-clock bound.

### Not in this PR

1. The Kubernetes capsule's own deadline still comes from its executor
   config, not from the run's limit. The runner's deadline applies to a
   Kubernetes run too.
2. A DAG run's child sub-workflows do not inherit the parent's
   `:execution-mode` (`dag_sub_workflow.clj` `task-sub-opts`), so they
   get no limit of their own. The earlier spec's per-task budget split
   is therefore not done. The parent's deadline still covers the DAG
   phase, and the cancel check reaches the children's LLM calls, which
   run on futures.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.workflow.runner-time-limit-test` (new): limit
   resolution, deadline expiry, the limit reaching acquisition and the
   capsule env-config, the context key, no phase after the deadline, a
   deadline passed during a phase (including the LLM cancel check), a
   completed run, stop over timeout, and a local run with no deadline.
2. `oci-cli-security-gate-test`: the keep-alive carries the limit,
   rounded up to whole seconds.
3. `oci-cli-test`: `create-container-time-limit-test` replaces
   `create-container-stop-timeout-test`.
4. Existing `runner-iteration-control-test`, `runner-preparation-test`
   and `runner-environment-runtime-config-test` pass.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results on this branch:

1. The nine namespaces above (`runner-time-limit`,
   `runner-iteration-control`, `runner-iteration`, `runner-preparation`,
   `runner-environment-runtime-config`, `runner-pipeline`,
   `runner-vocabulary`, `oci-cli-security-gate`, `oci-cli`): 157 tests,
   488 assertions, 0 failures, 0 errors.
2. All 247 workflow and dag-executor test namespaces: 1854 tests, 8144
   passing assertions, 1 failure and 1 error, both in
   `runner-checkpoint-test` `the-announced-path-is-absolute-for-a-relative-root`.
   That test fails the same way on main at 9ad010aee on this machine.
   The checkpoint store refuses the relative root because `/Volumes/Work`
   does not have the ownership it requires, so the test has no
   checkpoint path to check.

No test starts a real capsule.

## Deployment Plan

None. The limit applies to governed runs started after this merges.

## Related Issues/PRs

1. PR #506, closed unmerged: the earlier attempt on
   `feat/n11-artifact-export-timeout`.
2. `work/done/capsule-timeout-enforcement.spec.edn`: the earlier plan.
3. N11 §2.2 and §5.3; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Apache 2.0 header on the new sources
- [x] Timeout reported as data: execution error, `:timeout` anomaly,
      catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] New tests are under `components/workflow/test`, each well under
      100 ms
