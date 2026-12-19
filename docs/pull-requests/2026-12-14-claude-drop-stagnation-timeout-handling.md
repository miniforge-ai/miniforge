<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent): drop handling for the removed `:stagnation` timeout

## Overview

miniforge-ai/miniforge#2990 removed the LLM progress monitor's stagnation
timer, the only producer of a `:stagnation` timeout. This PR removes the code
downstream that still recognised that timeout type: the agent's result
boundary, the reviewer's backend-timeout classifier, and the
phase-software-factory implement result. Comments, docstrings and one catalog
message that listed `stagnation` as a timeout kind now list `stream-idle` and
`hard-limit`.

## Motivation

miniforge-ai/miniforge#2990 left this code in place so that main never stopped
handling a timeout the client could still produce. With that PR merged, nothing on main produces
`:stagnation`: `check-timeout` reports only `:hard-limit`, the stream reports
`:stream-idle`, and the network monitor reports `:network-drop`. The branches
below can no longer be reached, and the comments describing them are wrong.

## Changes in Detail

### `components/agent`

- `result_boundary.clj`: `adaptive-timeout-types` is
  `#{:stream-idle :hard-limit}`. `result-timeout-type` no longer maps a
  `"stagnation"` substring to `:stagnation`. Docstrings and the taxonomy
  comment list the three remaining types.
- `reviewer/llm_response.clj`: `backend-timeout-issue?` drops the
  `stagnation timeout` alternative from its regex. The regex still contains
  `timeout`, which matched every string the removed alternative matched, so
  its results do not change.
- `implementer.clj`: one comment.

### `components/phase-software-factory`

- `implement_result.clj`: `backend-timeout-in-result?` checks
  `#{:stream-idle :hard-limit}` and the message regex
  `type:\s*(stream-idle|hard-limit)`.
- `implement.clj`, `review_verdict.clj`: comments and a docstring.
- `messages/en-US.edn`: `:review/backend-timeout` lists stream-idle,
  hard-limit, or generic.

### Tests

- `result_boundary_test.clj`: the `:stagnation` cases are removed; the
  `network-drop-error?` counter-example uses `:hard-limit`.
- `implement_test.clj`: `backend-timeout-classifier-matches-stagnation-canonical-shape-test`
  is removed. The other `:stagnation` examples are removed or become
  hard-limit examples, including the counter-example for a message that names
  a timeout type without `type:`.
- `implement_retry_test.clj`: the `:stagnation` entry is dropped from the
  error map.
- `reviewer/llm_response_test.clj`: the timeout example is a hard-limit
  message.
- `implementer_test.clj`: a comment.

## Behaviour change

None for any result main can produce. A result persisted before that PR with a
`:stagnation` timeout (in `[:error :data :timeout :type]`, `[:timeout :type]`
or an error message) is no longer classified as a backend timeout by the agent
or the implement phase. The reviewer's message classifier is unchanged in
effect.

## Not in this PR

- `:review/stagnation` and the progress detector's repair-loop stagnation
  anomalies are review-loop convergence checks, not LLM timeouts, and are
  unchanged.
- `:stagnation-cap` in merge resolution is unrelated and unchanged.
- The workflow meta agent's progress monitor
  (`agent/meta/progress_monitor.clj`, `workflow/monitoring.clj`) still passes
  `:stagnation-threshold-ms`. Whether that supervisor is fixed or removed is a
  separate decision.

## Testing Plan

- [x] `clojure -M:dev:test` on this branch: the agent result-boundary,
  reviewer.llm-response, implementer and reviewer tests and the
  phase-software-factory implement and implement-retry tests (168 tests, 910
  assertions, 0 failures); and the other tests that name a backend timeout:
  gap-wiring, review-cause-event, review-reviewer-failure, and the workflow
  dag-resilience-failover, fsm and standard-guards-and-actions tests (61
  tests, 303 assertions, 0 failures).
- [x] clj-kondo on every changed Clojure file: 0 errors, 0 warnings.
- [x] Pre-commit hook on the commit.

## Related

- miniforge-ai/miniforge#2990: removed the stagnation timer.
- Operator decision, 2026-12-14: remove the stagnation timer if it is
  ceremony.
