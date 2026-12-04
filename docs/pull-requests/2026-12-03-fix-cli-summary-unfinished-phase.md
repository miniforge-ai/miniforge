<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a phase the run left unfinished is not shown as complete

## Overview

The compact run summary printed `✓` for every phase whose outcome was not a
failure or a skip. A phase the run left unfinished therefore read as done.
Now only a completed phase prints `✓`. A phase in any other state, such as
`:retrying` or a status the table does not know, prints `…`.

## Motivation

Found in the issue 2377 acceptance rerun on the Codex backend. A cancel
applied while the implementer ran left the implement phase result at
`:retrying`. The live event line said `✗ Phase :implement failure`, and the
summary below it said `✓ implement`.

`phase-summary-outcome` passes `:retrying` through unchanged, and
`phase-outcome-symbol` mapped every unlisted outcome to `✓`.

## Changes in Detail

1. `display-summary-lines/phase-outcome-symbol`: `:completed` maps to `✓`;
   `:failure`, `:failed` and `:error` map to `✗`; `:skipped` maps to `○`.
   Anything else maps to `…`.

## Testing Plan

1. New test in `cancelled_result_test.clj`: a `:retrying` implement phase
   prints `…`, a successful verify prints `✓`, and a failed review prints
   `✗`.
2. `cancelled-result-test`, `display-test`, `display-cost-test` under the
   shared JVM lock: 30 tests, 59 assertions, 0 failures.

## Deployment Plan

None. Display only.

## Related Issues/PRs

1. Refs #2377 (gap 3 of the rerun on c93b2df43, reproduced on ed0986fe7).

## Checklist

- [x] Only a completed phase shows ✓
- [x] Test covers retrying, completed and failed phases
