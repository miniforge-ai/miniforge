<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(llm): count every call a client completes in a usage ledger

## Overview

A run's summary reports only the tokens its agent roles report. Helper
calls on the same client, such as the implement curator's report and the
rules judge, spend tokens that reach no metric. This PR adds a usage
ledger to the LLM client. A client created with `:usage-ledger` adds every
call it completes: its tokens, its cost, and whether either is unknown.
The CLI will create one ledger per run and report its totals; that is the
next PR.

## Motivation

Found in the issue 2378 qualification rerun on the Codex backend. Codex's
own session logs show these calls in two runs, uncounted in miniforge:

| Run | Curator report | Rules judge | Backend preflight | Summary |
| --- | --- | --- | --- | --- |
| A | 225,301 | 349,016 | 13,689 | 397,432 |
| B | 171,552 | 324,545 | 12,642 | 300,724 |

The curator and the judge both use the run's `:llm-backend` client, the
same object the implementer uses. Counting at the client covers them, and
any future helper call, without threading usage through each caller.

## Changes in Detail

1. `ai.miniforge.llm.usage-ledger` (new):
   - `record` folds a response into the totals. Each response is a call;
     numeric `:tokens` and `:cost-usd` add.
   - A response whose usage is unknown sets `:tokens-unavailable?`, and
     `:cost-unavailable?` unless the backend reported a cost. Usage is
     unknown when the response is marked `:usage-unavailable?`, or when it
     failed without a `:usage` that has both counts. An error, a timeout or
     a cut call can spend tokens it never reports. Partial usage on a
     stream cut before its final usage event is marked at the client by
     #2589.
   - Tokens with no cost set `:cost-unavailable?`. A positive cache count
     counts as spending too. A Claude call that only read its cache
     reports 0 input and output tokens, and it is not free.
   - A response already marked `:cost-unavailable?` keeps the mark with a
     numeric cost: an empty-stream retry where only one invocation
     reported its cost carries that sum as a lower bound.
   - `create-ledger` and `record!` complete the namespace.
   - `record-call!` makes one call and records its response. A call that
     throws, such as an interrupt from the stall watchdog or a run stop, is
     recorded as a call with unknown usage, then rethrown. Its CLI may have
     run for minutes, and the throw leaves no usage report. The call gets
     a per-call recorder, `record-own!`: a call that makes more than one
     backend invocation records each one itself, as soon as its outcome is
     known, and `record-call!` then adds nothing more, whether the call
     returns or throws.
2. `CLIClient` gains a `usage-ledger` field. `complete*` and
   `complete-stream*` record each call through `record-call!` when it is
   set. `chat` goes through `complete`, so it is covered. A client without
   a ledger behaves as before. The record wraps the backend call inside
   main's system-prompt file wrapper (#2616): a failed write of that file
   starts no CLI and is not counted. When an empty stream is retried without
   streaming, `handle-streaming` records the empty first invocation as a
   call too, before the retry. It exited 0, so the backend ran it, and
   it reported no usage: it is unknown usage even when its stdout was
   blank. A cost it reported (a Claude result frame with `total_cost_usd`
   and no usage) is kept. The retry is recorded as soon as it returns
   (its own response), or as unknown usage if it throws, before the final
   `on-chunk` callback, so a callback that throws loses neither
   invocation. `complete-stream*` hands `handle-streaming` the recorder on
   the client. Since #2589, the response returned after the retry
   carries both invocations' costs; it is not recorded again, so the
   first invocation's cost is counted once. A stream that needs no retry
   is recorded the same way: its response is built and recorded before
   the final `on-chunk` callback, so a callback that throws does not turn
   its measured usage into unknown usage. The non-streaming CLI path and
   the HTTP path record their response before their final callback too
   (`usage-recorder`). A Claude run that ends on the rate-limit notice
   keeps the usage and cost it reported on its error response, as other
   failed streaming calls do, so the ledger counts them.
3. `responses/llm-success` marks a success built without a usage map, or
   with an empty one, `:usage-unavailable? true`. An HTTP provider that
   sends neither count produces the empty map. Its `:tokens` stays 0 so arithmetic holds,
   but the ledger no longer counts that 0 as measured. A reported usage
   of zero carries no mark. This covers the non-streaming CLI path, a
   streamed success with no usage, and HTTP providers that omit usage.
4. `create-client` takes `:usage-ledger`. The interface adds
   `create-usage-ledger`, `record-usage!` (for a call made outside a
   client, such as the CLI's backend preflight) and `usage-totals`.

## Testing Plan

1. `usage_ledger_test.clj`:
   - `record`: sums, an unpriced call, unreported usage, a call that
     spent nothing, and no ledger.
   - A client with a ledger counts two streamed calls and one buffered
     `chat`. The buffered call reported no usage, so the totals are marked
     as lower bounds. Calls that all reported usage leave no mark.
   - `record-usage!` adds an outside call.
   - A client without a ledger is unchanged.
   - A stream that throws mid-call propagates the exception, and the
     ledger counts the call with unknown tokens and cost.
   - A failed call with no usage, or one missing a count, is unknown
     usage; one with complete usage and a cost is exact.
   - A cache-only call with no cost leaves the cost incomplete.
   - A response marked `:cost-unavailable?` with a numeric cost leaves
     the totals' cost a lower bound.
   - An empty stream and its retry count as two calls, also when the
     retry throws; a blank first invocation is unknown usage even when the
     retry reports its own, and the first call's reported cost is kept.
   - A Claude call whose system prompt goes by file counts once; a failed
     write of that file counts nothing.
   - After an empty-stream retry, the ledger counts the first
     invocation's cost once. A final callback that throws after the retry
     leaves both invocations with their measured usage and no third,
     unknown call. A final callback that throws after a stream with no
     retry leaves that call's measured tokens; so does one on the
     non-streaming CLI path and on the HTTP path.
   - A rate-limited Claude run that reported usage and cost keeps both,
     on the response and in the ledger.
2. Mutation check: without recording in `complete*`, the client test
   fails. Without recording the thrown call, the throw test fails. Treating
   failed calls as exact fails 3 assertions. Dropping the cache check or
   the first-invocation record fails its test. Wrapping the ledger
   around the system-prompt file instead fails the failed-write case.
   Recording every throw even after a call recorded itself fails 3
   assertions (a third call); not recording a thrown retry fails the
   throwing-retry test. Recording the streamed response after the final
   callback again fails the no-retry callback test. Dropping the record
   on the non-streaming and HTTP paths, and the usage on the rate-limit
   error, fails those three tests (5 assertions).
3. All llm test namespaces under the shared JVM lock, after merging main:
   329 tests, 1834 assertions, 0 failures.

## Deployment Plan

None. Nothing creates a ledger until the CLI change lands.

## Related Issues/PRs

1. Refs #2378 (defect 2 of the 2026-12-04 rerun).
2. Next: the CLI creates one ledger per run, records the backend preflight
   and reports the totals.

## Checklist

- [x] Ledger counts calls, tokens, cost and unknowns
- [x] Every completed call on a client with a ledger is recorded
- [x] No behavior change without a ledger
