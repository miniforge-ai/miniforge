<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(cli): report a spec run's whole LLM usage, helper calls included

## Overview

A spec run now creates one usage ledger and gives it to both LLM clients
it builds: the workflow-selection client and the run client. Every call
made through them is counted, including the agent roles, the implement
curator's report and the rules judge. The result carries the totals as
`:execution/llm-usage`. The summary's `Tokens` and `Cost` come from them,
so they report the run's consumption and not only the agents' own calls.

## Layer

Adapter (CLI). Depends on #2590 (the ledger in the llm component); this
branch is stacked on it.

## Motivation

Found in the issue 2378 qualification rerun on the Codex backend. Run A's
summary said `Tokens: 397432`, while Codex logged 985,438 tokens for the
same run. The curator report (225,301) and the rules judge (349,016) were
never counted.

## Changes in Detail

1. `workflow-runner/run-workflow-from-spec!` creates the ledger and passes
   it to both `create-llm-client` calls and to `execute-with-events`. The
   ledger stays out of the pipeline context, so a checkpoint never holds
   an atom.
2. `context/create-llm-client` takes an optional ledger (a new arity).
   Other callers are unchanged.
3. `execution/execute-with-events` puts the ledger's totals on the result
   as `:execution/llm-usage`: `:calls`, `:tokens`, `:cost-usd`, and the
   `-unavailable?` marks. A sandbox-setup failure gets them too, because
   workflow selection may already have called the LLM.
4. The backend preflight is a real model call (about 13k tokens on Codex)
   made by running the backend CLI directly. Each probe attempt records
   its usage into the run client's ledger.
   - `preflight-support/preflight-usage` reads it with the backend's own
     stream parser: Codex's `turn.completed` line, or Claude's JSON
     `result` with its cost.
   - Output with no usage is marked unknown. So is a timed-out attempt,
     whose output may be blank although the model was working.
   - `llm/client-usage-ledger` returns the client's ledger.
5. `display-summary-lines/run-metrics`: when the result has
   `:execution/llm-usage`, the tokens, cost and their marks come from it,
   and the duration still comes from `:execution/metrics`. Both summary
   printers use it.

Phase metrics are unchanged: they still hold each agent's own calls.

## Testing Plan

1. `execution_test.clj`: with a ledger, the result carries its totals;
   without one, it carries no `:execution/llm-usage`.
2. `display_cost_test.clj`: a result with `:execution/llm-usage` reports
   the ledger's tokens and cost, with the run's duration. Without it the
   run's metrics are reported as they are.
3. `preflight_usage_test.clj`: Codex and Claude preflight output, output
   with no usage, a timed-out probe, and a finished probe with no output.
   A Codex probe records 1 call and its tokens into the client's ledger.
   `execution_test.clj` also covers the sandbox-failure result.
4. Mutation check: dropping the totals from the result, or ignoring them
   in the summary, fails 2 assertions. Dropping the probe's recording
   fails the ledger test. Dropping the sandbox-failure totals or the
   timeout mark fails its test.
5. Under the shared JVM lock, 0 failures for:
   - `execution-test`, `display-cost-test`, `display-test` and
     `cancelled-result-test`: 40 tests, 84 assertions.
   - `runner-control-wiring-test`, `run-identity-test`,
     `run-error-message-test` and `codex-network-access-test`: 14 tests,
     47 assertions. These stub `create-llm-client`.
   - `preflight-usage-test`, `preflight-test` and `usage-ledger-test`:
     28 tests, 103 assertions. `preflight-test` now passes the client to
     the Claude probe.

## Deployment Plan

Merge after #2590.

## Related Issues/PRs

1. Refs #2378 (defect 2 of the 2026-12-04 rerun).
2. Depends on #2590.

## Checklist

- [x] One ledger per spec run, on both clients
- [x] Totals on the result and in the summary
- [x] Backend preflight usage counted
