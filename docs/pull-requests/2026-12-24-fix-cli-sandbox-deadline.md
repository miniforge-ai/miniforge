<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): give a sandboxed spec run's capsule the run's deadline, and add `mf run --max-time`

## Overview

PR #3328 gives a governed run a deadline (N11 §2.2), and the capsule
that `run-pipeline` acquires stops itself by it (#3332). A sandboxed
spec run, one whose spec sets `:spec/sandbox`, acquires its capsule
earlier, in the CLI, before `run-pipeline` computes the run's limit, so
that capsule still ran `sleep infinity`. This PR, stacked on #3338,
closes that gap:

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

A local run, sandboxed or not, gets no limit, as before.

It also adds `mf run --max-time`, which sets the time limit of one
governed run. The default stays 6 hours (`:governed-time-limit-seconds`
in the runner's defaults.edn, from #3328):

1. The value is a positive whole number of seconds, or a number with an
   `m` or `h` suffix, such as `90m` or `12h`. Anything else is refused
   with `:run/max-time-invalid`, before anything starts.
2. The flag wins over the workflow's
   `[:workflow/config :max-total-time-seconds]`, which wins over the
   default (`runner-time-limit/with-run-time-limit`).
3. It applies where a run has a deadline: a governed run and a
   sandboxed run's capsule. --max-time sets only the run it is given. A
   DAG task run that run starts stops no later than its parent's deadline
   (#3338), and sooner when its own limit ends first: its workflow's
   `:max-total-time-seconds`, else 6 hours from its own start.
4. A local run, sandboxed or not, has no time limit, so the
   flag is refused there (`:run/max-time-governed-only`). So are
   `mf run --resume` (`:run/max-time-resume`) and a plan or DAG file
   (`:run/max-time-plan`), which runs locally. No default limit is added
   for local runs.
5. A limit too long for its deadline, in epoch milliseconds, to fit in a
   long is refused, naming both values (`:run/max-time-too-large`). The
   CLI does not set a Kubernetes executor config, so no capsule resource
   cap applies on this path.
6. `:status/pipeline-timeout`, the timed-out run's message, now names
   `mf run --max-time` as well as the workflow key.

## Motivation

A security review of #3328's first version found that a pre-acquired
capsule got no limit. On #3328's base, the
CLI's sandbox capsule lived until the CLI released it. The run itself
was bounded, because `acquire-environment` computes the limit on the
pre-acquired path too, but its capsule was not, against N11 §2.2.

The fix was part of #3328's review cycle. It is in another component,
the CLI base, and moved here so each PR stays under the 600-line
budget.

### After #3328's later reviews

PR #3328's `call-before-deadline` now returns `[result timeout]` when
the call returns after the deadline. With that, a sandbox capsule returned
late got the run's timeout but no cleanup, so it was never released.
`setup-sandbox-context` now puts a capsule returned by then in the
context, for the run's evidence, and returns its release as the cleanup.
`acquire-environment` keeps the CLI's timeout, with its cause, instead
of replacing it with its own, and gives no egress warning for a run that
timed out before it starts.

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

Its review of the `--max-time` head found one more (thread 5061787331):
`acquire-environment` skipped the egress warning only for a timeout it
found itself. A caller's own `:execution/timed-out-before-start`, with
no `:run-time-limit` in its opts, still got the warning, though the run
starts no phase. It now checks both.

Its review of e904e035d5 asked for the API surface class of the
functions this PR exports (thread 5062562751, API-001). They are class 1,
an internal domain boundary: Clojure values and EDN, called in-process.
The docstrings of `workflow.interface` and `workflow.interface.pipeline`
now say so.

Its overview of 306aa00d0a asked whether the timeout message's seconds
were right. For a sandboxed run they were not: the CLI sets the run's
deadline before the capsule's setup, and the runner then computed the
limit again from its own later start. So "Run passed its deadline, N
seconds after it started" gave the --max-time value less the setup
time. `with-run-time-limit` now keeps the run's start as
`:run-started-ms` and reports the limit from it. A run that another run
starts has its own opts, so its message counts from its own start.

Its review of b70e73f705 found that this PR named the sandbox path
`mf run --sandbox`, a flag `mf run` does not declare (thread
5068367445). The CLI turns the sandbox on from the spec: `:spec/sandbox`,
which `run-workflow-from-spec!` reads. This PR changes how that path's
capsule gets the deadline, and adds no flag, so its text now names the
spec's setting.

Its review of 599907915e found that this PR said a child run inherits
its parent's deadline exactly (thread 5078969652). A DAG task run gets
the parent's deadline as an upper bound: `with-run-time-limit` takes the
earlier of it and the task's own limit, and `task-sub-opts` does not
pass `--max-time` on. The overview, docs/configuration.md, the
`max-time` namespace docstring and `:status/pipeline-timeout` now say
that the task runs stop no later than the parent's deadline.

## Changes in Detail

| File | Change |
|------|--------|
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | `with-run-time-limit` (the runner's, with the clock read now) and `capsule-deadline-ms`, for a caller that acquires the run's capsule itself. |
| `cli/workflow_runner.clj` | `base-context` applies `workflow/with-run-time-limit` before `setup-sandbox-context` can acquire the capsule. |
| `cli/workflow_runner/sandbox.clj` | `prepare-sandbox` reads the deadline first, skips the eager image build with one, and puts the deadline in the selection config and the capsule's env-config. `setup-sandbox-context` runs it through `workflow/call-before-deadline` and `workflow/acquisition-timeout`, and puts a timeout in the context as `:execution/timed-out-before-start`. |
| `workflow/runner_outcome.clj` | `acquisition-timeout`: the run's timeout for an acquisition that returned an error after the deadline. |
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | Export `call-before-deadline` and `acquisition-timeout`. |
| `workflow/runner_preparation.clj` | `acquire-environment` acquires nothing when opts carry `:execution/timed-out-before-start`, keeps that timeout, and gives no egress warning then. |
| `cli/workflow_runner/max_time.clj` (new) | `parse-seconds`, `max-time-seconds` (refused for a run that is not governed) and `refuse-for!`, with catalog text for each refusal. |
| `cli/main.clj`, `cli/workflow_runner/help/flag_specs.clj` | `--max-time` for `mf run` and `mf workflow execute`. |
| `cli/main/commands/run.clj` | Passes `--max-time` to the workflow runner; refuses it with `--resume` and for a plan or DAG file. |
| `cli/workflow_runner.clj` | `run-workflow-from-spec!` turns `--max-time` into `:max-time-seconds`, kept in the context so the runner's own computation of the limit keeps it. |
| `workflow/runner_time_limit.clj` | `with-run-time-limit` takes `:max-time-seconds` first, and bounds the deadline to a long; `longest-limit-seconds`. |
| `workflow/interface/pipeline.clj`, `workflow/interface.clj` | Export `longest-limit-seconds`. |
| `config/cli/messages/en-US.edn`, `config/workflow/messages/en-US.edn` | The help line, the five refusals, and `:status/pipeline-timeout` naming `--max-time`. |
| `workflow/runner_defaults.clj`, `config/workflow/runner/defaults.edn` | The default's docstring and comment name `mf run --max-time`. |
| `docs/configuration.md` | "Timeouts and budgets" lists a governed run's time limit and the two ways to set it. |
| `cli/workflow_runner/sandbox_test.clj` | The deadline reaches the capsule's env-config; with a deadline no image is built first; a deadline passed before setup, or an acquisition failing after it, gives the timeout; a failure before it is a sandbox error; a governed spec run gives its capsule and `run-pipeline` the same deadline. |
| `workflow/runner_preparation_test.clj` | A caller's timeout acquires nothing, and gives no egress warning with or without a `:run-time-limit`. |
| `workflow/interface.clj`, `workflow/interface/pipeline.clj` | Each namespace docstring declares API surface class 1 (API-001). |
| `workflow/runner_time_limit.clj` | `with-run-time-limit` keeps the run's start as `:run-started-ms`, and `:time-limit-ms`, which the timeout message reports, runs from that start to the deadline. |
| `tasks/dogfood_command.clj` | `run-parse-opts`, `bb dogfood`'s copy of the `run` entry's option spec, declares `--max-time` as the CLI does; `dogfood-run-spec-test` compares the two. |

### Known limits

1. `prepare-sandbox` called on its own still throws the run's timeout
   when the deadline has passed. `setup-sandbox-context` turns that into
   the run's timeout result.
2. A DAG task run whose workflow sets no limit of its own stops 6 hours
   after its own start, the default, even when `--max-time` gives its
   parent a later deadline.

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
   `run-workflow-from-spec!` with the sandbox on and a fixed clock gives its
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

After `--max-time` and the late-capsule fix:

1. `max-time-test` (new): `90m`, `2h`, `3600` and `1` parse; `0`, `0m`,
   `-1`, `1.5h`, `06h`, `6d`, `6 h`, `h` and the empty string are
   refused as invalid; a limit over the longest, or with more digits
   than a long holds, is refused as too large, naming both values; a
   run that is not governed is refused; `refuse-for!` refuses only with
   a flag.
2. `max-time-run-integration-test` (new, under `projects/miniforge/test`
   because the run takes 240 ms): a governed spec run with
   `--max-time 90m` gives its pipeline `:max-time-seconds` 5400 and a
   5,400,000 ms limit; a local one is refused before any pipeline runs.
3. `run-test`: `--max-time` reaches the workflow runner as given, and
   `mf run --resume` with it exits 1 without resuming.
   `host-only-paths-test`: a plan file run with it exits 1 and the plan
   never runs.
4. `runner-time-limit-test`: the flag wins over the workflow's limit, a
   12-hour flag computed again a second later keeps its deadline, a
   local run gets no limit from it, and the longest limit's deadline
   fits in a long, computed again 5 s later without overflow.
5. `sandbox-test`: a capsule returned after the deadline gives the
   run's timeout, stays in the context and is released by the cleanup.
   `runner-preparation-test`: a caller's timeout with its cause is kept
   past the deadline, with no egress warning.

Results: the 15 namespaces of the mutant run pass, 3 runs of 3. They
are the CLI run, sandbox, host-only, run-identity, thrown-run-spec,
execution and mode tests, `runner-preparation-test`,
`runner-time-limit-test`, and three project tests:
`max-time-run-integration-test`, `sandbox-run-deadline-integration-test`
and `governed-egress-warning-integration-test`.
Warm, best of three, every new brick test takes under 85 ms. 14 source
mutants, each caught: the flag ignored by `with-run-time-limit` (4
failed assertions), the deadline not bounded to a long (1), the longest
limit a second too long (1), the unit ignored (7), the longest bound
skipped (2), any mode allowed (3), `:max-time-seconds` dropped from the
spec run's context (2), the flag not passed to the runner (1), a resume
or a plan file taking the flag (1 and 2), the late capsule not released
or left out of the context (1 each), the caller's timeout replaced (1),
and the egress warning given for a timed-out run (1).

After the dogfood copy and the run-start fix: `bb test:dev` passes (183 tests, 1007
assertions, 0 failures). Both run-start mutants were caught: the limit reporting
the pipeline's remaining time (1 failure in the brick tests, 2 in the project
tests) and the run's start not kept for the runner's call (1 and 2). With each
restored, 0 failures. The brick and project sets, 19 namespaces counting the
nested-run, acquisition, warnings and rate-limit tests, ran 3 times with 0
failures and 0 errors. Warm, best of three,
`test-a-sandbox-runs-timeout-counts-from-the-runs-start` takes 345 ms, in the
project tests.

## Deployment Plan

None. #3332 and #3328 are merged. Merge #3338, then this PR.

## Related Issues/PRs

1. #3338, this PR's base: a nested run keeps its parent's deadline.
2. #3328 (merged): a governed run's deadline.
3. #3332 (merged): the OCI capsule stops itself by its deadline.
4. N11 §2.2; N11 §12 N11.CP.2 (time bounds).

## Checklist

- [x] Timeout reported as data: the run's `:pipeline-timeout` error and
      `:anomalies.executor/timeout`, catalog text
- [x] `bb lint:stratum-files` passes without warn mode
- [x] clj-kondo clean on changed files
- [x] The tests of 100 ms or more are under `projects/miniforge/test`;
      the other new tests take under 100 ms
- [x] Each `--max-time` refusal has catalog text; nothing starts before it
