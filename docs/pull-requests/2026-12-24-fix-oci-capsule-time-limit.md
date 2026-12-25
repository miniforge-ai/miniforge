<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): an OCI capsule stops itself by its deadline

## Overview

N11 §2.2 (Capsule Boundaries, **Time**) says a capsule MUST enforce the
task timeout and MUST stop itself when it expires. An OCI capsule
(Podman, Docker or nerdctl) ran `sleep infinity` as its main process, so
it lived until the run released it. This PR makes the capsule honour a
time limit or a deadline when it is given one:

1. `launch/build-launch-plan` makes the keep-alive `sleep <seconds>` when
   env-config carries `:time-limit-ms`, rounded up to whole seconds, so
   the capsule never stops before the limit. When `sleep` exits, the
   container stops and every command in it ends. Without a limit the
   keep-alive is `sleep infinity`, as before.
2. env-config may carry `:deadline-ms` instead, the epoch millisecond
   the capsule's run must end by. `acquire-environment!` turns it into
   the `:time-limit-ms` left at launch: after any image build and after
   the image's digest resolves, which can pull the image, and just
   before the security gate builds the plan
   (`launch/gate-before-deadline`, `launch/with-launch-time-limit`).
   Time spent acquiring is not added to the capsule's life. With no
   time left then, or once the gate has run, it launches nothing and
   returns the standard `:timeout` error, with the catalog text
   `:oci/deadline-passed`.
3. `container/create-container` no longer derives `--stop-timeout` from
   the plan's `:time-limit-ms`.

No caller on main passes `:time-limit-ms` or `:deadline-ms` to an OCI
capsule yet, so this PR changes nothing for any current run. #3328,
stacked on this PR, gives a governed run's capsule its deadline.

## Motivation

This is the executor half of N11 §2.2 for the default governed runtime.
It was the first commit of #3328. That PR grew past the 600-line PR
budget once its review fixes landed, so it is split by component: this
PR is the dag-executor part, and it holds on its own.

The deadline form answers a Copilot finding on #3328: a capsule given
the run's whole limit at acquisition outlives the run by however long
the run took to get there. Reading the clock at launch bounds the
capsule by the run's deadline.

Why remove the derived `--stop-timeout`: that flag is the wait between
SIGTERM and SIGKILL when something stops the container, not a lifetime.
With a limit of an hour it would become `--stop-timeout 3600`, and a
plain `podman stop` of that capsule would wait an hour. `sleep` runs as
PID 1, and PID 1 ignores SIGTERM, so only the SIGKILL after that wait
would end it. The release already passes its own wait (`stop -t`).

### Review fixes

Copilot's review of this PR found two gaps, fixed here:

1. The clock was read before the gate resolved the image's digest, so
   a slow pull could launch a keep-alive that ran past the deadline.
2. An explicit nil `:time-limit-ms` next to a `:deadline-ms` made
   `with-launch-time-limit` throw.

## Changes in Detail

1. `dag-executor` `oci_cli/launch.clj`: new private `keep-alive-command`,
   `["sleep" "<seconds, rounded up>"]` for a limit and
   `["sleep" "infinity"]` without one. `build-launch-plan` uses it for
   `:command`.
2. `dag-executor` `oci_cli/container.clj`: `create-container` drops the
   derived `--stop-timeout`. Its docstrings say the plan's command
   carries the limit.
3. `dag-executor` `oci_cli/process.clj`: the `default-stop-timeout`
   docstring now says it is the release's `stop -t` wait, not a floor for
   a derived value.
4. `dag-executor` `oci_cli/launch.clj`: new `deadline-passed?` (true
   when `:deadline-ms` is at or before a given time),
   `with-launch-time-limit` (env-config with the `:time-limit-ms` left
   until `:deadline-ms`, or the given limit when that is earlier, a nil
   limit counting as none; unchanged without a deadline),
   `deadline-passed-result` (the `:timeout` result) and
   `gate-before-deadline`. That one reads the clock, refuses the launch
   when the deadline has passed, and otherwise runs the gate on
   `with-launch-time-limit` of env-config. It reads the clock again
   after a passing gate and refuses the launch if the deadline passed
   meanwhile.
5. `dag-executor` `oci_cli.clj`: `acquire-environment!` resolves the
   image's digest first and hands it to the gate, then runs the gate
   through `gate-before-deadline`.
6. `config/dag-executor/runtime/messages/en-US.edn`: `:oci/deadline-passed`.

### Behaviour for callers that pass no limit

`keep-alive-command` returns `["sleep" "infinity"]` for a nil limit,
which is the command main uses. The removed `--stop-timeout` was added
only when the plan carried `:time-limit-ms`. `with-launch-time-limit`
returns env-config unchanged when it has no `:deadline-ms`, so the gate
sees the same config as on main. A caller that passes neither key gets
the same `run` argv as on main. The `oci-cli-test` case "without a plan
the container keeps running until released" checks it. The digest is
resolved by the same function as on main, once, before the gate rather
than inside it, and the gate gets it unchanged.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `oci-cli-security-gate-test`: the keep-alive carries the limit
   (`build-launch-plan-passes-optional-fields-through-test`), rounded up
   to whole seconds (`build-launch-plan-rounds-the-keep-alive-up-test`).
2. `oci-cli-test`: `create-container-time-limit-test` replaces
   `create-container-stop-timeout-test`. A plan's limit reaches the
   container as its keep-alive, `--stop-timeout` is never passed, and a
   container without a plan runs `sleep infinity`.
3. `oci-cli-security-gate-test`: `with-launch-time-limit-test` (time
   left, an earlier given limit kept, unchanged without a deadline, nil
   included), `deadline-passed?-test`, and
   `gate-before-deadline-test` (the gate sees the time left; a deadline
   passing while the gate runs, or before it, launches nothing), and
   `acquire-bounds-the-capsule-by-its-deadline-test` (a passed deadline
   returns `:timeout` and creates no container; a deadline ten minutes
   ahead launches `sleep` for no more than the time left; with a
   resolver that takes 30 ms, the time left is read after it, and a
   deadline 10 ms ahead launches nothing).
4. `execution-plan-test`, `session-mount-test` and `executor-test`,
   unchanged, still pass.
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.
6. Mutants: `deadline-passed?` always false (launch past the deadline),
   `with-launch-time-limit` returning env-config unchanged (ignore the
   deadline), `with-launch-time-limit` dropping a given earlier limit,
   `with-launch-time-limit` treating a nil limit as a number, and
   `gate-before-deadline` without the check after the gate. The gate
   tests catch each one. A source mutant that restores the old order,
   resolving the digest inside the gate after the clock is read, fails
   the resolver case.

Results on this branch: the five namespaces above, 155 tests, 570
assertions, 0 failures, 0 errors. `acquire-bounds-the-capsule-by-its-deadline-test`
takes 85 ms, most of it the two 30 ms resolver delays; the other new
tests take 1 ms or less. All five mutants and the source mutant are
caught.

No test starts a real capsule.

## Deployment Plan

None. Nothing passes a limit or a deadline until #3328 merges.

## Related Issues/PRs

1. #3328, stacked on this PR: a governed run's deadline, given to its
   capsule.
2. PR #506, closed unmerged: the earlier attempt on
   `feat/n11-artifact-export-timeout`. Only its `--stop-timeout` part
   landed, which this PR removes.
3. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] No change for callers that pass no limit or deadline
- [x] A refused launch is data: the `:timeout` result code and catalog
      text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] Tests stay under `components/dag-executor/test`, each well under
      100 ms
