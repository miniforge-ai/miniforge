<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: unreported LLM usage reads as unavailable, not as 0 tokens

## Overview

A Codex turn cut before it completes reports no usage. The run summary
still printed `Tokens: 0 | Cost: $0.0000`, a measured zero for consumption
nobody measured. The fact that usage is unknown now travels from the LLM
response to the summary. The summary prints `Tokens: unavailable` and
`Cost: unavailable`. When the rest of the run was measured, it prints a
lower bound (`Tokens: at least N`).

## Motivation

Found in the issue 2378 qualification rerun on the Codex backend. A cancel
killed Codex while its turn ran. Codex reports usage only on
`turn.completed`, and its own session log for that call has no token
count. Miniforge recorded `:tokens 0` at the implementer, the phase and
the summary.

## Changes in Detail

1. LLM client (`handle-streaming`): when the CLI wrote any line but
   reported no complete final usage, the response carries
   `:usage-unavailable? true`. Complete means a final usage event
   (Claude's result frame, Codex's `turn.completed`) with both an input
   and an output count (`cli-output/complete-usage?`). Per-message usage
   from a Claude run cut before its result frame is a lower bound.
   - A CLI that wrote nothing gets no mark: nothing ran far enough to
     spend tokens.
   - No cost is estimated from incomplete usage, because it would read as
     the call's cost. A cost the backend reported (`total_cost_usd`)
     stays.
   - The token sums in the success and error builders treat a `nil`
     count as 0. Codex keeps a missing count as `nil`, and the old
     `get` default threw a NullPointerException on it.
2. Agent: `result-boundary/normalize-llm-result` passes the mark through.
   The implementer puts `:usage-unavailable? true` in its result's
   `:metrics` when the primary or recovery turn carries it. Each path that
   rebuilds the metrics keeps the mark:
   - `result-boundary/error-response`, the shared failure helper for the
     planner, tester and implementer.
   - The reviewer's timeout result, which builds its own metrics.
   - A recovery turn that produced no artifact; its sentinel carries the
     mark.
   - `implement-result/with-implementer-spend`, where the curator's
     no-files result stands in for the implementer's. It keeps
     `:cost-unavailable?` too.
   - A turn with unknown usage and no reported cost puts
     `:cost-unavailable? true` in the implementer's metrics, even when the
     other turn (primary or recovery) reported a cost. The no-artifact
     recovery sentinel carries the recovery turn's cost for this check.
   - The LLM client's empty-stream fallback: when the first invocation
     wrote output but no usage, the fallback's response is marked too.
     A cost the first invocation reported (a Claude result frame can carry
     `total_cost_usd` without usage) adds to the retry's, and the sum is
     `:cost-unavailable? true` when either one's cost is unknown.
   - A role whose invoke function threw, such as the stall watchdog's or
     a run stop's interrupt during the LLM stream. The agent wrapper
     (`invoke-impl`) turns the throw into an error result, which used to
     carry a plain `:tokens 0`. Its metrics now carry the mark: the call
     may have run for minutes, and a throw leaves no usage report. The
     catch is now `try+` (rule 211), and an `Error` still propagates.
   - A submission recovery: both turns ran, and the recovery is a fresh
     session, so the result's metrics add the other turn's tokens and cost
     to the turn the result was built from. Before, the primary turn's
     spend was dropped when the recovery's result stood in, and the
     recovery's when it produced no artifact. The no-artifact sentinel
     now always carries the recovery turn's spend. A two-turn total with
     an unpriced turn is `:cost-unavailable? true`.
   - A recovery turn that throws, such as on an interrupt. The turn fails
     with the throw's error, as it did at the agent boundary, but keeps
     the primary turn's measured spend, and the recovery's usage and cost
     are unknown.
   - A response's `:cost-unavailable?` (see the empty-stream fallback
     below) passes through normalization, `error-response`, the reviewer's
     timeout result and the implementer's metrics.

   The planner, tester and reviewer build their own success metrics in
   `planner.clj`, `tester.clj` and `reviewer.clj`. All three are over the
   three-layer budget, so the pre-commit stratum check refuses any edit to
   them until each is split. Their phase metrics do not carry the mark
   yet. The run summary does not
   depend on them once the client usage ledger (#2590, #2591) reports
   the run's tokens; the ledger records each response's own mark.
3. Workflow: `context/merge-metrics` turns a phase's `:usage-unavailable?`
   (or a rolled-up run's `:tokens-unavailable?`) into `:tokens-unavailable?`
   on the run's metrics. It sets `:cost-unavailable?` only when the phase
   has no `:cost-usd`, so a cost the backend reported stays exact. The DAG roll-ups
   (`dag-finalize`, `dag-plan`, `execution-dag`) carry `:tokens-unavailable?`
   the way they carry `:cost-unavailable?`.
4. CLI: the metrics line prints `unavailable` when no usage was measured,
   `at least N (some usage was not reported)` when some was, and the
   measured count otherwise.

Also, from the post-merge review of #2580: when the stream call itself
throws, such as an interrupt on cancel or a read failure, `handle-streaming`
first logs the lines it could not parse, then rethrows. Before, a throw
skipped that warning.

## Testing Plan

1. `usage_unavailable_test.clj` (llm): a cut Codex turn carries the mark
   and no `:tokens`. A completed turn reports 120 tokens and no mark. A CLI
   that wrote nothing gets no mark. These are also marked:
   - a Claude run cut before its result frame, with no cost estimate;
   - a Codex `turn.completed` missing a count, which also no longer
     throws.
   A complete Claude result frame carries no mark, and a reported cost
   with no usage stays exact.
   `interface_test.clj`'s hard-limit cut test now expects the mark and no
   estimated cost. `stream_parse_anomaly_test.clj`: a stream that throws
   after a bad line logs the warning, and the exception propagates.
2. `result_boundary_test.clj` (agent): the mark passes through
   normalization.
3. `tokens_unavailable_metrics_test.clj` (workflow): phase merges, a later
   measured phase, a rolled-up run, the DAG roll-up, and a real pipeline
   run all keep the mark.
4. `display_cost_test.clj` (CLI): `Tokens: unavailable`,
   `Tokens: at least 3000`, and a measured count.
5. `usage_unavailable_marker_test.clj` (agent) and
   `implement_result_usage_test.clj` (phase): the error helper, the reviewer
   timeout, the no-artifact recovery sentinel and the curator stand-in keep
   the mark. `usage_unavailable_test.clj` also covers the empty-stream
   fallback. Reverting each of these five fixes fails its test.
6. `invoke_error_shape_test.clj` (agent) and `implement_test.clj` (phase):
   a role that throws carries the mark, through the implement phase's
   metrics. An `Error` propagates. Removing the mark fails both.
   `usage_unavailable_marker_test.clj` also covers a no-artifact recovery:
   both turns' tokens and cost add up, a reported cost with unknown usage
   stays exact, and an unpriced recovery leaves the cost incomplete.
   `implementer_test.clj`'s recovery max-turns cut now expects both turns'
   tokens. Removing the addition fails 5 assertions.
   A recovery that throws keeps the primary's spend, with the throw as the
   error; a response's cost marker reaches the metrics and the error
   helper. `usage_unavailable_test.clj`: the empty-stream fallback adds the
   first invocation's reported cost and marks a sum missing the retry's.
   Removing each of these fails its test.
7. Mutation check: removing the mark at the LLM client, the result
   boundary, the merge or the display fails 9 assertions across the four
   namespaces.
8. These four namespaces, plus `cost-unavailable-metrics-test`,
   `codex-native-events-test` and `unknown-cost-test`, under the shared
   JVM lock: 30 tests, 186 assertions, 0 failures.

## PR size

This PR exceeds the 600-line budget (about 930 reportable lines). It grew
over nine Copilot rounds, each finding another path that dropped the mark.
The fixes span the llm, agent, phase, workflow and CLI layers, and each
fix ships with the test that fails without it. Splitting now would
separate each fix from its test, or leave main with a mark that some
layers carry and others drop.

MINIFORGE_PR_BUDGET_OVERRIDE: one feature (unknown LLM usage marked end to
end) grown by nine review rounds of edge-case fixes, each with its own
regression test; still far below the size at which Copilot stops
reviewing.

## Deployment Plan

None. Metrics gain optional keys; the metrics schema is an open map.

## Related Issues/PRs

1. Refs #2378 (defect 1 of the 2026-12-04 rerun).
2. #2580 (merged) also edits the response tails in `handle-streaming`;
   main is merged in and both additions are kept.

## Checklist

- [x] Unknown usage marked at the LLM client
- [x] Mark carried through implementer, phase, workflow and DAG metrics
- [x] Summary prints unavailable or a lower bound, never a measured 0
- [x] Tests at each layer, with a mutation check
