<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# fix(mcp-context-server): context_read offset counts lines from 1

## Overview

`context_read` now reads `offset` as the 1-based number of the first line to
return, the same as the Read tool it replaces. `offset` 0, 1 and no offset all
start at the first line.

## Motivation

Dogfood run 5 (`work/spec-kanban-thrown-run.spec.edn`, 2026-12-11) deleted
the first line, `;; Title: Miniforge.ai`, from every file its implementer
rewrote: `workflow_runner.clj`, `spec_kanban.clj` and the workflow
`interface.clj`.

The implementer read each file with `context_read` and `offset` 1 to start at
the top, as it would with the Read tool. `context_read` treated `offset` as a
0-based index and skipped line 1. The implementer then wrote the whole file
back with `context_write`, without that line. Its stream dump has 32
`context_read` calls: 27 pass `offset`, and 5 of those pass 1.

The deletion also kept `interface.clj` in the run's diff. The implementer
"reverted" it by reading and rewriting it the same way, so the file stayed
one line short, and the policy judge had it to judge in every verify round.

## Changes

1. `apply-offset-limit` in
   `bases/mcp-context-server/src/ai/miniforge/mcp_context_server/context_cache/text.clj`
   skips `offset` − 1 lines, and none for an `offset` of 0, 1, nil or a
   negative number.
2. The `offset` description in `tool-registry.edn` says it is 1-based, as in
   the Read tool, with 1 as the first line.

A caller that still passes a 0-based index now gets one line earlier than it
asked for: one line of overlap, never a missing line.

## Testing Plan

1. `context_cache_test` and `context_cache_additional_test` assert:
   1. `offset` 3 returns from the third line.
   2. `offset` 1, with or without a limit covering the whole file, returns
      the file unchanged.
   3. 0, 1 and nil give the same result, and a negative `offset` starts at the
      first line.
   4. `handle-context-read` with `offset` 1 returns the first line on a cache
      hit.
2. All five mcp-context-server test namespaces pass: 57 tests, 166
   assertions, 0 failures.
3. With the old `apply-offset-limit` restored, the two offset namespaces fail
   with 7 failures.

## Deployment

No migration. Agents read the new description the next time a run starts its
context server.

## Related

1. Stacked on the split of `context_cache.clj` into namespaces of at most
   three strata, which this change needed before the hook would accept an
   edit to `apply-offset-limit`.
2. Dogfood run 5 also failed for a second reason: policy-judge calls ran
   past their deadline in every verify round. That is diagnosed and fixed
   separately.
