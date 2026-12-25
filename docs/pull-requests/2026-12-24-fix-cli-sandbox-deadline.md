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

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | `with-run-time-limit` (the runner's, with the clock read now) and `capsule-deadline-ms`, for a caller that acquires the run's capsule itself. |
| `cli/workflow_runner.clj` | `base-context` applies `workflow/with-run-time-limit` before `setup-sandbox-context` can acquire the capsule. |
| `cli/workflow_runner/sandbox.clj` | `prepare-sandbox` takes the run's `:run-time-limit` and puts its deadline in the capsule's env-config. |
| `cli/workflow_runner/sandbox_test.clj` | The deadline set on the context reaches the capsule's env-config. |

### Known limits

1. When the deadline has already passed, `prepare-sandbox` throws the
   run's `:anomalies.executor/timeout` (from `capsule-deadline-ms`)
   rather than returning a failed run. The CLI computes the deadline
   just before, so only a limit shorter than that gap, such as 0
   seconds, reaches this.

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
- [x] The changed test takes under 100 ms
