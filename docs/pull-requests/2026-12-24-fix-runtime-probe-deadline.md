<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(dag-executor): end runtime probes by the run's deadline

## Overview

Before a governed run acquires its capsule, the runner builds the
executor registry and selects an executor. Both probe the container
runtime with `<runtime> info`, each probe with a fixed 5 s timeout. The
auto-probe tries Podman, then Docker, and `select-executor` probes the
winner again through `available?`, so one acquisition can spend about
15 s in probes. The run's deadline did not reach them.

This PR bounds the probes by a `:deadline-ms` in the runtime config:

1. `descriptor/runtime-info` takes an optional deadline. Its probe's
   timeout is the 5 s or the time left, whichever is less. Once the
   deadline has passed, no probe runs and the runtime is reported
   unavailable with the catalog text `:descriptor/probe-deadline-passed`.
2. `selector/select-runtime` passes the config's `:deadline-ms` to every
   probe, on the explicit and the auto-probe path.
3. The OCI executor's `available?` passes the `:deadline-ms` of the
   config it was built with.

Without `:deadline-ms` nothing changes. On main nothing sets
`:deadline-ms` in the registry config, so on its own this PR changes
nothing at runtime. PR #3328 puts a governed run's deadline in the
registry's `:docker` config (`runner-environment/with-probe-deadline`).

After the deadline, every probed runtime is reported unavailable with
the deadline reason, so no executor is selected and
`acquire-execution-environment!` throws `:anomalies.executor/unavailable`.
With PR #3328, a governed run does not report that as "no runtime
available": `outcome/call-before-deadline` catches an anomaly thrown
after the deadline, and the run fails with its timeout, an
`:anomalies.executor/timeout` anomaly whose `:execution/error-type` is
`:pipeline-timeout` and whose `:timeout/cause` is
`:anomalies.executor/unavailable`. It starts no phase.

## Motivation

Copilot found this on PR #3328 (thread 5054461228). A run with a 1 s
limit could hold its run-owner lock several seconds past its deadline
while the probes ran. N11 §2.2 requires the capsule to enforce the
task's timeout, and the probes are part of acquiring it.

`descriptor.clj` and `selector.clj` were already over stratum-lint's
limit of three layers on main (four and five), so no change to them
could pass the pre-commit hook. The first two commits split them with no
behaviour change:

1. The selector's probe helpers move to a new `selector-probe`
   namespace. `selector/probe-order` stays, as an alias, for
   `dag-executor.interface/runtime-probe-order`.
2. The descriptor's schema and validation move to a new
   `descriptor-schema` namespace. stratum-lint's autofix regroups the
   rest of `descriptor.clj` under its computed layers, which accounts
   for most of that file's diff.

This is its own PR, off main, so PR #3328 stays within its budget. It
is the lower stratum, the dag-executor, and it stands alone.

## Changes in Detail

| File | Change |
|------|--------|
| `runtime/selector_probe.clj` (new) | `probe-order`, `probe-kind!`, `probe-summary`, `supported-probe-order` and `run-auto-probe`, moved from `selector`. `probe-kind!` passes the config's `:deadline-ms` to `runtime-info` when it has one; `run-auto-probe` takes the deadline. |
| `runtime/selector.clj` | `select-explicit`, `select-auto` and `select-runtime` only. `select-auto` passes the config's `:deadline-ms`. |
| `runtime/descriptor_schema.clj` (new) | `DescriptorSchema`, `validate-descriptor-result` and `validate-descriptor!`, moved from `descriptor`. The validation message comes from the catalog. |
| `runtime/descriptor.clj` | `make-descriptor` validates through `descriptor-schema`. `run-probe` takes its timeout and the wait for a killed probe to exit. `runtime-info` takes an optional deadline. New `shutdown-grace-ms` cuts that wait to the deadline. |
| `runtime/process.clj` | `destroy-process-tree!` takes an optional wait, `graceful-shutdown-ms` by default. |
| `runtime/oci_cli.clj` | `available?` passes its config's `:deadline-ms`. |
| `config/dag-executor/runtime/messages/en-US.edn` | `:descriptor/invalid-schema`, `:descriptor/probe-timeout` (moved from code) and `:descriptor/probe-deadline-passed`. |
| `runtime/oci_cli_test.clj` | Calls `descriptor-schema/validate-descriptor-result`. |

`probe-kind!` and `available?` call the one-argument `runtime-info`
when there is no deadline, as before. The selection tests stub that
arity.

### Review fixes

Copilot's review of 87d421f6a (thread 5055240168): a probe killed at
its timeout went through `destroy-process-tree!`, which waits up to 1 s
(`graceful-shutdown-ms`) for an exit after SIGTERM, then up to 1 s
after SIGKILL. A probe that ignores SIGTERM held acquisition, and the
run's owner lock, about 1 s past the deadline. `run-probe` now takes
that wait from `shutdown-grace-ms`: the usual 1 s, cut to what the
deadline leaves when the probe is killed. A probe whose timeout is the
deadline gets no wait, so SIGKILL follows SIGTERM at once. With no
deadline, the wait is 1 s, as before.

Copilot's review of e0ca3f64b (thread 5055701327): the timeout was
computed before the process and its stream readers were set up, and
the wait then still took the whole of it, so slow setup pushed the kill
past the deadline. `run-probe` now takes the deadline itself
(`[exe template timeout-ms deadline-ms]`). It fixes the probe's end,
`timeout-ms` after the call starts, before starting the process, and
waits only what is left of it after setup, nothing when none is. The
grace after each signal is computed at the kill from the time the
deadline leaves then: `shutdown-grace-ms` now takes only that.

### Bounds left on purpose

1. After the probe exits, `run-probe` reads its stdout and stderr with
   no bound. A child that `info` left running and that holds the pipes
   would keep the read open. The probe itself is killed at its timeout.
2. The deadline bounds each probe, not the selection as a whole: a
   probe never runs past the deadline, and none starts after it.
3. A probe killed with no wait is not waited for: the call returns once
   SIGKILL is sent, and the JVM reaps the process.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `probe-deadline-test` (new, component): the probe gets 5 s with no
   deadline or one far off, the time left with a deadline 1 s off, and
   none at all past the deadline, where the runtime is unavailable with
   the catalog text. The explicit and the auto-probe path, and the OCI
   executor's `available?`, each pass the deadline. `shutdown-grace-ms`
   gives 1 s with no deadline or one far off, the time left when the
   deadline is nearer, and 0 when the deadline is reached or passed at
   the kill.
2. `runtime-probe-deadline-integration-test` (new, under
   `projects/miniforge/test`, because it starts a process and waits
   300 ms): a fake runtime whose `info` hangs is reported unavailable
   in under 2 s, and its process is gone. One whose `info` ignores
   SIGTERM is reported unavailable in under 1 s, and its process is
   gone. With the full 1 s wait (mutant 6) it fails. Setup that lasts
   until the deadline (the stream readers held until then): a probe
   that ignores SIGTERM is killed less than 500 ms past the deadline,
   and its process is gone.
3. Existing `selector-test`, `executor-test`,
   `executor-runtime-selection-test` and `oci-cli-test` pass.
4. Mutants, each must be caught:
   1. `runtime-info` ignoring the deadline.
   2. `probe-kind!` dropping it.
   3. `run-auto-probe` dropping it.
   4. `select-auto` dropping it.
   5. `available?` dropping it (source mutant).
   6. `shutdown-grace-ms` always giving the full 1 s.
   7. `run-probe` waiting the whole timeout after setup (source mutant).
5. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Results: 12 namespaces, those of items 1 and 2, the item 3 tests with
`oci-cli-container-test` and `oci-cli-image-test`, and
`exec-argv-test`, `session-mount-test`,
`environment-deadline-integration-test` and the CLI's
`main-doctor-test`, ran 187 tests and 808 assertions. One assertion failed:
`environment-deadline-integration-test/a-command-keeps-default-int-and-quit-test`
expected exit 130 for SIGINT and got 0. That run was started as a
background job of a non-interactive shell, which starts with SIGINT and
SIGQUIT ignored, and the test's child inherited that. Rerun in the
foreground, `environment-deadline-integration-test` passed: 23 tests,
66 assertions, 0 failures. The test is on main and this PR does not
change it.

All four var mutants were caught (6 errors, 2, 1 and 1 failed
assertions), and the `available?` source mutant failed 1 assertion.
`probe-deadline-test` takes under 1 ms, and
`runtime-probe-deadline-integration-test` 318 ms.

After the review fix (`shutdown-grace-ms`, its test, mutant 6 and the
SIGTERM-ignoring case in the project test): the same 12 namespaces ran
188 tests and 815 assertions, with 0 failures and 0 errors, including
`environment-deadline-integration-test`. All five var mutants were
caught (6 errors, then 2, 1, 1 and 3 failed assertions), and the
`available?` source mutant failed 1 assertion. `probe-deadline-test`
takes under 1 ms, and `runtime-probe-deadline-integration-test`, both
cases, 671 ms.

After the second review fix (the deadline into `run-probe`, its three
cases, test renames): `probe-deadline-test`,
`runtime-probe-deadline-integration-test` and `oci-cli-test` ran 79
tests and 285 assertions, with 0 failures and 0 errors. Source mutant 7
failed the delayed-setup case, 1 assertion. `probe-deadline-test`
takes under 1 ms, and the project test 1695 ms for its three cases.
The other nine namespaces of the earlier runs were not rerun; CI runs
them.

## Deployment Plan

None. With PR #3328 merged, a governed run's probes end by its
deadline, and a run whose deadline passes before a runtime is picked
fails with its timeout. Without it, nothing sets `:deadline-ms`, and
nothing changes at runtime. This PR merges cleanly with
PR #3328's chain in either order.

## Related Issues/PRs

1. PR #3328 (`fix/governed-pipeline-timeout`): gives the registry config
   the run's deadline.
2. PR #3352 (`fix/worktree-provision-deadline`): the same bound for
   worktree provisioning.
3. N11 §2.2; N11-delta §3 (runtime selection).

## Checklist

- [x] Apache 2.0 header on the new sources
- [x] Probe text from the runtime message catalog
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] Component tests each take under 100 ms; the process test is a
      project test
