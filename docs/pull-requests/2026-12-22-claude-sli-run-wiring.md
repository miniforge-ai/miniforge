<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): a spec-driven run feeds the meta loop's SLIs through its own events

## Overview

`run-workflow-from-spec!` now subscribes the process-wide meta-loop context to
the run's event stream through `agent/attach-run-stream!`, and unsubscribes in
the run's `finally`. The run's `:workflow/completed`, `:workflow/failed` and
gate events give the meta loop its SLI-1, SLI-6 and SLI-4 entries, translated
and applied by the SLI feed and subscriber that #3221 and #3225 added. An
interrupted run, whose `:workflow/failed` carries no failure class, adds no
entry: it is a cancellation, which N3 §3.21 leaves out of failure counts.

`record-workflow-outcome!`, which the runner called once per run with a status
and no failure class, is removed. The rn-04 spec moves to `work/done`.

## Motivation

Before this change the runner recorded one workflow entry per run by calling
`record-workflow-outcome!` with the run's status and a nil failure class. The
meta loop's SLI-4 (gate pass rate) and SLI-6 (unknown failure rate) had no
inputs from real runs, and nothing dropped old entries from the store.

rn-04, cut down in #2974 to this gap, asks for the SLI inputs to come from each
run's event stream. #3221 translates events into store entries, #3225 applies
them to the store with retention for the longest SLI window, and #3226 puts the
failure class on a spec-driven run's `:workflow/failed` event, on both the
returned-failure and the thrown paths. This PR connects them to the runner.

## Changes in detail

| File | Change |
|------|--------|
| `agent/meta/loop.clj` | `attach-run-stream!` replaces `record-workflow-outcome!`. It subscribes the context's metrics store to a run stream and passes the reliability engine's configured windows, so the store keeps entries for the longest one |
| `agent/interface.clj`, `agent/interface/meta.clj` | Export `attach-run-stream!`; drop `record-workflow-outcome!` |
| `cli/workflow_runner.clj` | `attach-meta-loop-feed!` subscribes under `[::sli-feed workflow-id]` right after the run registers with the operator channel, inside the run's `try`. A failure to attach is swallowed, as the cycle trigger's is, so the meta loop cannot fail a run. The `finally` unsubscribes. `trigger-meta-loop-after-workflow!` takes no arguments, runs the cycle and waits up to `(control/meta-loop-cycle-wait-ms)` for it. Before, the cycle was a future nothing waited on, and `finish!` calls `System/exit 1` right after a failed run, so a one-shot process could exit before its cycle finished. A run that throws a classified failure also starts the cycle, then rethrows the same exception: its failed event has fed an entry, and in a one-shot process the store is lost once the process exits, so no later cycle would evaluate it |
| `cli/workflow_runner/control.clj` | `meta-loop-cycle-wait-ms` reads `[:workflow :meta-loop-cycle-wait-ms]` from the merged user config, and falls back to `default-meta-loop-cycle-wait-ms`, 5 s, when that is not a positive integer. It sits beside `meta-loop-context!`; in the runner itself it would raise the trigger a stratum and give the runner a fourth layer (SL003) |
| `cli/.../config-schema.edn`, both `default-user-config` files | The new key is typed `:integer` in the user-config schema and ships at 5000, as `[:workflow :max-concurrent-test-runs]` does |
| `cli/workflow_runner/execution.clj` | `thrown-failure-class` is public, so the runner starts a cycle for exactly the throws whose failed event names a class |
| `agent/meta/sli_feed.clj` | A `:workflow/failed` without `:failure/class` gives no entry. N3 §3.1 requires the class on every failure; the CLI publishes a failed event without one only for an interrupted run, a cancellation it has no cancel record to report as `:workflow/cancelled`. Before this PR only a returned run reached the outcome recorder, so attaching the feed would otherwise start counting interrupted runs as failures, against N3 §3.21 |
| `cli/.../spec_run_harness.clj` | New: one spec-driven run with every collaborator outside the process stubbed, shared by the runner tests |
| `cli/.../run_identity_test.clj` | Uses the shared harness instead of its own copy of the stubs |
| `cli/.../meta_loop_feed_test.clj` | New: what one spec-driven run puts in the meta-loop store, including none for an interrupted run, the configured cycle wait and its fallback, and the cycles a returned, thrown or interrupted run starts, counted with the runner's own trigger the moment the run returns or throws |
| `config/.../user_defaults_test.clj` | The shipped default wait is 5000 |
| `agent/.../loop_test.clj` | Run-stream tests for SLI-1, retention by the longest window and SLI-4 first-evaluation counting; the `record-workflow-outcome!` test is removed with the function |
| `agent/.../sli_fixtures.clj`, `sli_feed_test.clj` | `gate-event` moves into the shared fixtures, for the loop tests to use; a failed event without a class now gives no entry |
| `reliability/.../engine_test.clj`, `sli_test.clj` | Two docstrings named `record-workflow-outcome!` as the source of a workflow entry; they now name the SLI feed |
| `work/` | rn-04 moves to `work/done`; `QUEUE.md` regenerated, which drops the reliability-taxonomy section rn-04 was alone in |

Behavior to note:

- A cancelled run still skips the cycle trigger. Its terminal event gives no
  workflow entry (N3 §3.21), so the entries its earlier gate events added wait
  for the next run's cycle.
- An interrupted run rethrows, adds no workflow or failure entry and starts no
  cycle. The CLI still publishes `:workflow/failed` for it, as before; only
  the meta loop's count changes.
- A run that throws any other failure starts the cycle, as a returned run
  does, and the runner rethrows the original exception.
- A run that starts a cycle waits for it, up to
  `[:workflow :meta-loop-cycle-wait-ms]` (5 s by default), before it returns or
  rethrows. A cycle computes over the in-process store and calls no model, so
  the wait is normally short. A cycle still running then carries on in the
  background, as every cycle did before; a cycle that fails is swallowed, as
  before.
- The runner reads the wait before it starts the cycle. A wait that cannot be
  read starts no cycle, and the run returns or rethrows as it would have. A
  user config whose `:workflow` is not a map is one such case: it parses, then
  makes the defaults merge throw.
- Each run subscribes under its own id and has its own reducer state, so two
  runs in one process count their gates separately.
- The production context comes from `opsv-control/context`, which builds it
  with `agent/create-meta-loop-context`, so it carries the `:metrics-store`
  and `:reliability-engine` that `attach-run-stream!` reads.

## Acceptance criteria

| rn-04 criterion | Test |
|-----------------|------|
| A run's completed or failed event adds one workflow entry, and `compute-cycle!` reports SLI-1 | `loop-test/run-stream-feeds-the-metrics-store-test` |
| A failed spec-driven run's failed event carries its failure class and adds a failure entry, for a returned failure and a throw, and `compute-cycle!` reports SLI-6 | `meta-loop-feed-test/a-failed-run-feeds-its-failure-class-test`, `a-thrown-run-feeds-a-failed-entry-test` |
| Only the first evaluation of a gate in a phase of a workflow id adds a gate entry | `loop-test/run-stream-counts-each-gates-first-evaluation-in-a-phase-test` (SLI-4 of 0.0, 0.5 and 1.0 for the spec's three cases), and the feed tests from #3221 |
| Each spec-driven run is counted once | `meta-loop-feed-test/a-completed-run-feeds-one-workflow-entry-test` |
| A run's stream is unsubscribed when the run ends | `meta-loop-feed-test/events-after-the-run-reach-no-store-test` |
| The store drops entries older than the longest configured window | `loop-test/run-stream-keeps-entries-for-the-engines-longest-window-test`, and `sli-subscriber-test/expired-entries-dropped-from-every-vector-test` from #3235 |

## Testing plan

- The changed namespaces (`agent.meta.loop-test`, `sli-feed-test`,
  `cli.workflow-runner.meta-loop-feed-test`, `run-identity-test`,
  `reliability.engine-test`, `sli-test`, `config.user-defaults-test`,
  `cli.config-schema-test` and `config-schema-source-scan-test`) plus
  `sli-subscriber-test`, whose store prune this builds on: 54 tests,
  216 assertions, 0 failures.
- With the config read ignored, `the-cycle-wait-comes-from-config-test`
  fails.
- With the trigger's earlier catches (`ExecutionException`, then
  `InterruptedException`), `a-cycle-wait-that-cannot-be-read-leaves-the-run-alone-test`
  fails twice: a completed run returns no result, and a thrown run rethrows
  the lookup's exception instead of its own. With the wait read after the
  cycle starts, as before, its `no cycle started` assertion fails in 4 of 5
  rounds in one JVM (the cycle races the check).
- `the-cycle-wait-comes-from-config-test` runs a cycle that never finishes
  under the configured wait, and the run still returns its result. With the
  wait's bound removed, it hangs: a 240 s run of that test alone is killed.
- The agent component suite: 737 tests, 3720 assertions, 0 failures.
- The CLI base suite: 791 tests, 3220 assertions, 0 failures.
- After the wait moved before the cycle: the 36 workflow-runner test
  namespaces, 285 tests, 856 assertions, 0 failures.
- The runner tests that restore the real trigger fix its wait at
  `default-meta-loop-cycle-wait-ms`, so they do not read the host's user
  config. With `MINIFORGE_HOME` pointing at a config whose wait is 1 ms,
  `meta-loop-feed-test` passes; with that stub removed, it has 2 failures
  and 1 error.
- With the `try` around `attach-meta-loop-feed!` removed,
  `a-meta-loop-that-cannot-start-leaves-the-run-alone-test` fails, so the
  test covers the guard.
- With the feed's class check removed (the `translate-failed` of #3221),
  `an-interrupted-run-feeds-no-entry-test` and `failed-without-class-test`
  both fail.
- With the runner's catch removed, `a-thrown-run-feeds-a-failed-entry-test`
  fails on its cycle count.
- With the trigger's wait removed (the cycle a future nothing waits on),
  `meta-loop-feed-test` fails in each of 5 rounds in one JVM; with the wait,
  all 5 rounds pass.
- clj-kondo reports 0 errors and 0 warnings on the changed files, and
  stratum lint passes on each.
- Each commit is under the 200-line commit budget. The PR is at 600, the
  most `bb pr-budget` allows.

## Deployment plan

No migration. `[:workflow :meta-loop-cycle-wait-ms]` is optional; without it
a run waits up to 5 s for its cycle. The meta loop's SLIs start counting gate
results and failure classes from the first spec-driven run after deploy.

## Related

- rn-04 spec, now `work/done/rn-04-sli-slo-engine.spec.edn`; cut to this gap in #2974
- #3221 translates a run's events into SLI entries
- #3225 applies them to the metrics store
- #3235, which this builds on, drops expired entries from every vector in the store
- #3226 puts the failure class on a spec-driven run's failed event
- #3229 moved the context cycle out of the meta-loop namespace

## Checklist

- [x] Tests ship with the code (rule 716)
- [x] Each commit under 200 reportable lines; PR under 600
- [x] Stratum lint and clj-kondo clean on the changed files
- [x] No `record-workflow-outcome!` reference remains
- [x] Spec moved to `work/done` and the queue regenerated
