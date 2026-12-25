<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): give the `mf run --sandbox` capsule the run's deadline

## Overview

PR #3328 gives a governed run a deadline (N11 §2.2), and the capsule
that `run-pipeline` acquires stops itself by it (#3332). `mf run --sandbox`
acquires its capsule earlier, in the CLI, before `run-pipeline` computes
the run's limit, so that capsule still ran `sleep infinity`. This PR,
stacked on #3338, closes that gap:

1. `workflow-runner` `base-context` now computes the run's limit first,
   with the new `workflow/with-run-time-limit`.
2. `workflow-runner.sandbox/prepare-sandbox` takes that
   `:run-time-limit` and gives the capsule its deadline as env-config
   `:deadline-ms` (the new `workflow/capsule-deadline-ms`). The OCI
   executor gives the capsule the time left as it launches (#3332).
3. `run-pipeline` keeps that deadline: `with-run-time-limit` keeps an
   earlier deadline already in the opts (#3328), so the run and its
   capsule end at the same time.
4. A sandbox that fails after the deadline, or whose deadline passed
   before setup, gives the run's timeout. The CLI passes it to
   `run-pipeline` as `:execution/timed-out-before-start`, the way a
   governed run whose own acquisition times out does. The run then
   fails with its `:pipeline-timeout` error and the timeout's
   response-chain entry, and starts no phase. A failure before the
   deadline is still a `:sandbox-setup-failed` result.
5. With a deadline, `prepare-sandbox` builds no image before acquiring
   the capsule. The OCI executor builds a missing task image during
   acquisition, under the deadline (#3332). The deadline is also read
   first and passed to runtime selection, so no runtime is probed after
   it, and PR #3364 can bound each probe by the time left.

A local run, with or without `--sandbox`, gets no limit, as before.

## Motivation

A security review of #3328's first version found that a pre-acquired
capsule got no limit. On #3328's base, the
CLI's sandbox capsule lived until the CLI released it. The run itself
was bounded, because `acquire-environment` computes the limit on the
pre-acquired path too, but its capsule was not, against N11 §2.2.

The fix was part of #3328's review cycle. It is in another component,
the CLI base, and moved here so each PR stays under the 600-line
budget.

### Review fixes

Copilot's review of this PR left four threads, on three gaps:

1. The sandbox test set `:run-time-limit` itself, so it did not show
   that the CLI computes it (thread 5053715524). A new test runs
   `run-workflow-from-spec!` with a fixed clock. The governed capsule
   and `run-pipeline` get the same deadline, and a local run gets
   neither.
2. An acquisition that failed after the deadline became
   `:sandbox-setup-failed` and lost the timeout (threads 5053715546 and
   5054048472). It now gives the run's timeout, as item 4 above
   describes.
3. `prepare-runtime-executor!` built a missing image with no bound
   before the deadline was read (thread 5054048448). Item 5 above fixes
   it.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | `with-run-time-limit` (the runner's, with the clock read now) and `capsule-deadline-ms`, for a caller that acquires the run's capsule itself. |
| `cli/workflow_runner.clj` | `base-context` applies `workflow/with-run-time-limit` before `setup-sandbox-context` can acquire the capsule. |
| `cli/workflow_runner/sandbox.clj` | `prepare-sandbox` reads the deadline first, skips the eager image build with one, and puts the deadline in the selection config and the capsule's env-config. `setup-sandbox-context` runs it through `workflow/call-before-deadline` and `workflow/acquisition-timeout`, and puts a timeout in the context as `:execution/timed-out-before-start`. |
| `workflow/runner_outcome.clj` | `acquisition-timeout`: the run's timeout for an acquisition that returned an error after the deadline. |
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | Export `call-before-deadline` and `acquisition-timeout`. |
| `workflow/runner_preparation.clj` | `acquire-environment` acquires nothing when opts carry `:execution/timed-out-before-start`. |
| `cli/workflow_runner/sandbox_test.clj` | The deadline reaches the capsule's env-config; with a deadline no image is built first; a deadline passed before setup, or an acquisition failing after it, gives the timeout; a failure before it is a sandbox error; a governed spec run gives its capsule and `run-pipeline` the same deadline. |
| `workflow/runner_preparation_test.clj` | A caller's timeout acquires nothing. |

### Known limits

1. `prepare-sandbox` called on its own still throws the run's timeout
   when the deadline has passed. `setup-sandbox-context` turns that into
   the run's timeout result.

## Testing Plan

Run with a temporary `MINIFORGE_HOME`:

1. `ai.miniforge.cli.workflow-runner.sandbox-test`: `prepare-sandbox`
   with no limit acquires as before, and the deadline on the context
   reaches the capsule's env-config through `setup-sandbox-context`.
2. The CLI run tests (`run-test`, `run-exit-code-test`,
   `workflow-runner.execution-test`, `execution-mode-test`,
   `governed-client-test` and others) and the tests #3328 and #3338
   list still pass.
3. Mutant: `workflow/capsule-deadline-ms` replaced by one that returns
   nil. It must be caught.
4. clj-kondo reports nothing on the changed files, and
   `bb lint:stratum-files` passes on them.

Result on this branch, the whole chain after the merges with #3332 and
main's #3326: 50 namespaces, the ones #3328 and #3338 list, ran 494
tests and 1784 assertions, with 0 failures and 0 errors. All 13 mutants
of the chain were caught: three of #3332's, for the acquisition bound;
the six of #3328; the three of #3338 not already in the list of #3328;
and this one. The sandbox test case takes under 10 ms.

After the review fixes:

1. `sandbox-test`, `test-a-sandbox-past-the-deadline-gives-the-runs-timeout`:
   with a deadline, selection gets it and `:ensure-image? false`. A
   deadline passed before setup probes nothing and gives the run's
   timeout. An acquisition failing after the deadline gives the timeout,
   with its error code as `:timeout/cause`. One failing before it is a
   sandbox error.
2. `sandbox-run-deadline-integration-test`, under
   `projects/miniforge/test` because the run takes about 670 ms:
   `test-a-sandbox-capsule-and-its-run-share-the-deadline`. A governed
   `run-workflow-from-spec!` with `--sandbox` and a fixed clock gives its
   capsule and `run-pipeline` the same deadline. A local run gives
   neither one.
3. `runner-preparation-test`, `test-a-callers-timeout-acquires-nothing`:
   opts that carry a caller's timeout acquire no capsule and keep the
   timeout.
4. Var mutants, each must be caught: `acquisition-timeout` returning
   nil, `call-before-deadline` calling F whatever the deadline, and
   `workflow/capsule-deadline-ms` returning nil.
5. Source mutants, each must be caught: `prepare-sandbox` without
   `:ensure-image? false`, and `acquire-environment` ignoring
   `:execution/timed-out-before-start`.

Results:

1. The 8 namespaces `sandbox-test`, `sandbox-clone-target-test`,
   `runner-preparation-test`, `governed-client-test`, `execution-test`,
   `execution-mode-test`, `run-test` and `run-exit-code-test`, with the
   moved test still in `sandbox-test`: 43 tests, 158 assertions, 0
   failures, 0 errors.
2. The three var mutants were caught (2 failures, 1 error, 5 failures),
   and so were the two source mutants (1 failure each).
3. After the move, `sandbox-test` and
   `sandbox-run-deadline-integration-test` gave 3 tests, 17 assertions, 0 failures, 0 errors.

## Deployment Plan

None. Merge in order, back to back: #3332, #3328, #3338, then this
PR.

## Related Issues/PRs

1. #3338, this PR's base: a nested run keeps its parent's deadline.
2. #3328: a governed run's deadline.
3. #3332: the OCI capsule stops itself by its deadline.
4. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Timeout reported as data: the run's `:pipeline-timeout` error and
      `:anomalies.executor/timeout`, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] The test of 100 ms or more is under `projects/miniforge/test`;
      the other new tests take under 100 ms
