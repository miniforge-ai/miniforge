<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): a stream that throws part-way records what it reported

## Overview

The usage ledger (#2590) counts a call that throws as a call with unknown
usage and no tokens. A streamed call that throws part-way has often
already reported usage, sometimes its final totals. This PR records what
it reported instead. Stacked on #2590; it was split out to keep #2590
under the 600-line PR budget.

## Motivation

Copilot's review of #2590 at 95d7e9a91. The stream parser calls `on-chunk`
for each chunk after folding that chunk's usage and cost. A callback that
threw, on the chunk that carried the final usage or earlier, left
`handle-streaming` through its `try+`. `record-call!` then counted the call
as unknown usage with 0 tokens, though the ledger already had the measured
totals in hand. An interrupt or a read failure mid-stream lost its
per-message usage the same way.

## Changes in Detail

1. `interrupted-stream-response` (stratum 0, `llm_client.clj`) builds the
   ledger's view of a stream that threw. Its usage is exact once the CLI's
   final usage arrived (Claude's result frame, Codex's `turn.completed`),
   with the reported cost, else the table estimate, as for a stream that
   returns. Before that, the per-message usage is a lower bound, marked
   `:usage-unavailable?`.
2. `handle-streaming`'s `try+` around the stream records that response
   through the call's own recorder before rethrowing. `record-call!` adds
   nothing more for a call that recorded itself, so the call counts once.
   The `record-own!` binding moves up so the catch can use it.
3. Comment only: the `CLIClient` comment and the `record-call!` docstring
   said only an empty-stream retry records its own invocations. Since
   #2590's last rounds every streaming path does, before its final
   callback; both now say so.

## Testing Plan

1. New test `a-callback-that-throws-mid-stream-keeps-what-was-reported-test`:
   - A callback that throws on Codex's `:done?` chunk (`turn.completed`)
     leaves 1 call with exact tokens and no unknown mark.
   - A callback that throws on Claude's `:done?` chunk (the result frame)
     leaves 1 call with its tokens (44) and reported cost (0.02), with no
     unknown mark.
   - The same throw when the result frame reports usage but no cost, on
     the priced `claude-sonnet-4-6`, leaves the price-table estimate as
     the call's cost, with no unknown mark.
   - A Claude callback that throws before the result frame leaves 1 call
     with the per-message tokens (55) as a lower bound, marked unknown.
2. Mutation check: without the record in the catch, 4 assertions fail;
   without the unknown mark before the final usage, 1 fails; without the
   table estimate, 2 fail; without the cost, 3 fail.
3. All llm test namespaces under the shared JVM lock: 330 tests, 1847
   assertions, 0 failures.

## Deployment Plan

None. Nothing creates a ledger until #2591 lands.

## Related Issues/PRs

1. Refs #2378.
2. Stacked on #2590 (usage ledger). Retargets to main once #2590 merges.

## Checklist

- [x] A stream that throws after its final usage keeps exact usage
- [x] A stream that throws earlier keeps per-message usage as a lower bound
- [x] The call is counted once
