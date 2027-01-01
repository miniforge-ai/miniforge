<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent): planner prompt ids are valid UUIDs

## Overview

The planner prompt now gives its example plan real UUIDs, and tells the
planner that every id must be a valid UUID. It no longer says the runtime
fills in placeholder ids, which it never did.

## Motivation

A dogfood run failed in its plan phase because the plan file did not read.
The planner had numbered its eight tasks by letter, from `a1000000-...` to
`h1000000-...`, following the prompt's example ids `aaa...`, `bbb...` and
`ccc...`. `g` and `h` are not hex digits, so the EDN reader rejected
`#uuid "g1000000-..."`, and with it the whole plan.

The prompt's own text made this likely:

- The example plan used `#uuid "..."`, `#uuid "aaa..."`, `#uuid "bbb..."`
  and `#uuid "ccc..."`, none of which reads as EDN.
- The user template said to write `#uuid "<any-uuid>"` placeholders "that
  I'll fill in". Nothing fills them in: the runtime reads `plan.edn` with
  `edn/read-string`, so a placeholder makes the plan unreadable.
- The submission section said `#uuid "<any-uuid>"` is fine.

## How it works

- The example plan's id is `00000000-0000-4000-8000-000000000000`, and its
  three tasks are `...0001`, `...0002` and `...0003`. Decimal digits are
  valid hex, so a planner that numbers its tasks the same way writes valid
  ids.
- The user template says each id is 32 hex digits, 0-9 and a-f only, in
  8-4-4-4-12 groups. No two tasks share an id. The runtime fills in
  nothing, and one malformed `#uuid` makes the whole plan unreadable.
- The note after the example names the tasks by position, since they no
  longer have letter names.
- The `Write` example in the submission section uses a valid UUID too.

## Changes in Detail

| File | Change |
|------|--------|
| `components/agent/resources/prompts/planner.edn` | Valid UUIDs in the example plan and the `Write` example; the id rule in the user template; the note names tasks by position |
| `components/agent/test/ai/miniforge/agent/prompts_test.clj` | Every `#uuid` literal in the planner prompt reads as a UUID, and the example plan reads as EDN with a different UUID for each task |
| `docs/pull-requests/2027-01-01-claude-planner-example-uuids.md` | This doc |

## What this leaves out

This PR does not change what happens when a plan file fails to read. In
the failed run, the plan phase ended with no retry and no message back to
the planner. Feeding the read error back would let the planner fix its
own file, but that is a change to the planner session, not the prompt.

## Testing

- `ai.miniforge.agent.prompts-test` and `ai.miniforge.agent.planner-test`
  pass.
- With main's `planner.edn`, the new test fails, so it catches the old ids.
- clj-kondo, cljfmt and stratum-lint report nothing on the test file.
