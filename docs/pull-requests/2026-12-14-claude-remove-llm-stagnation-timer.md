<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(llm): remove the progress monitor's stagnation timer

## Overview

The LLM client's progress monitor had two limits: a stagnation timer (no
activity for `:stagnation-threshold-ms`, 120 s by default) and a hard limit on
a run's total time (`:max-total-ms`). A keepalive thread refreshed the
stagnation timer every third of its threshold while the client's reader thread
was alive, so on a streaming CLI call the timer could only fire before the
keepalive's first tick.

This PR removes the stagnation timer, its threshold, the keepalive thread and
the keepalive interval. `check-timeout` now reports only `:hard-limit`.

## Motivation

The timer was meant to catch a hung agent. Dogfood telemetry shows it never
did:

- The logs of 71 dogfood runs, 2026-12-04 to 2026-12-14, hold no stagnation
  timeout.
- Its one recorded production firing was a false kill. The reviewer builds one
  progress monitor per review and reuses it across split sessions and the
  enumeration retry. `process-stream-lines` checks the monitor before the
  keepalive's first tick, so a session that starts more than the threshold
  after the shared monitor's last activity is killed at once with
  `:stagnation`. miniforge-ai/miniforge#1159 records one such kill on the
  2026-06-14 rn-03 dogfood ("no progress for 318398ms") and routed it to
  `:reviewer/backend-timeout`.

A real hang is caught by the stream's line timeout instead: no stdout line for
`:line-timeout-ms` (420 s) ends the call as `:stream-idle`. The hard limit and
the network-drop monitor are unchanged.

## Changes in Detail

### `components/llm`

- `progress_monitor.clj`: `create-progress-monitor` no longer takes or stores
  `:stagnation-threshold-ms`. `check-timeout` returns `{:type :hard-limit ...}`
  once the run passes `:max-total-ms`, else nil. `start-keepalive!` and its
  stop-join constant are gone. Chunk, file-write and activity recording, and
  the `:stagnant-cycles` statistic `get-stats` returns, are unchanged.
- `stream_exec.clj`: no keepalive thread is started or stopped around the
  stream loop. `default-stagnation-threshold-ms`, `keepalive-interval-ms` and
  `keepalive-min-interval-ms` are gone.
- `llm_client.clj`: the fallback monitor is built from `:max-total-ms` alone.
- `cli_output.clj`: `terminated-by` no longer maps `:stagnation`.
- `client-defaults.edn`: `:default-stagnation-threshold-ms` is gone.
- Docstrings in `interface.clj`, `network_health.clj` and
  `network_monitor.clj` no longer describe the timer or the keepalive.

### `components/agent` prompt configs

`implementer.edn`, `planner.edn`, `reviewer-planner.edn` and `reviewer.edn` drop
`:stagnation-threshold-ms` from their `:prompt/progress-monitor` and
`:prompt/submission-retry-monitor` maps, and the comments that justified each
value. `:max-total-ms` and `:min-activity-interval-ms` are unchanged.

### Tests

- `progress_monitor_test.clj` (project) and `llm/interface_test.clj`: the
  stagnation and keepalive tests are removed; the hard-limit tests stay. A
  new case checks that recent activity does not stop the hard limit. Another
  pins the removal: a monitor idle for 5 minutes, inside its hard limit,
  reports no timeout. It fails on the base commit with `:stagnation`.
- `planner_test.clj` and `reviewer_test.clj`: the stagnation floor constants
  and assertions are removed; the `:max-total-ms` floors stay. The reviewer's
  miniforge-ai/miniforge#1159 regression test now drives a hard-limit timeout
  and still expects `:reviewer/backend-timeout`.

## Behaviour change

- An LLM call is no longer ended for 120-180 s without parsed activity. It
  runs until its output ends, its stream is silent for 420 s, its role's
  `:max-total-ms` passes, or the network-drop monitor fires.
- A reviewer session that reuses the review's monitor is no longer killed at
  its start with `:stagnation`.

## Not in this PR

- Code downstream that still handles a `:stagnation` timeout
  (`result_boundary.clj`, `reviewer/llm_response.clj`, the
  phase-software-factory implement result and review verdict) becomes
  unreachable here. A follow-up PR removes it once this one merges, so main
  never stops handling a timeout the client can still produce.
- The workflow meta agent's progress monitor (`agent/meta/progress_monitor.clj`)
  still passes `:stagnation-threshold-ms`, which the LLM monitor now ignores.
  Whether that supervisor is fixed or removed is a separate decision.

## Testing Plan

- [x] `clojure -M:dev:test` plus the project test paths, on this branch's head:
  all 31 llm test namespaces; the agent planner, reviewer, result-boundary,
  reviewer.llm-response and implementer tests; the phase-software-factory
  implement and implement-retry tests; the workflow monitoring test; and the
  project `progress-monitor-test` and `meta-agent-test`. 548 tests, 3157
  assertions, 4 failures. All 4 are in `network-probe-proxy-test`, and the
  same 4 fail on the base commit.
- [x] The idle-monitor case, added after Copilot's review: `progress-monitor-test`
  passes on this branch (7 tests, 39 assertions) and fails that case on the
  base commit, where `check-timeout` returns `:stagnation` after 300000 ms.
- [x] clj-kondo on every changed file: no new findings.
- [x] Pre-commit hook on each commit.

## Related

- Operator decision, 2026-12-14: remove the stagnation timer if it is
  ceremony.
- miniforge-ai/miniforge#1159: the rn-03 false stagnation kill.
- miniforge-ai/miniforge#2825: the reviewer's 1200 s per-review limit, from the
  same telemetry.

## Checklist

- [x] Every claim above traced to the code or the dogfood logs
- [x] No test skipped or disabled
- [x] Commits under 200 reportable lines; PR under 600
