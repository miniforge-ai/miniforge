<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): file the thrown-run spec under work/done

**Branch:** `chore/file-spec-kanban-thrown-run`

## Overview

`work/spec-kanban-thrown-run.spec.edn` is done: dogfood run 8 implemented
it, and the change merged as #3293 after review. This PR moves the spec to
`work/done/`, as the run's own kanban move did in the checkout it ran in,
so the spec is no longer listed as outstanding work.

## Motivation

A spec left under `work/` after its change merged is still listed as
outstanding, by the live scan and in the checked-in `work/QUEUE.md`. A
dogfood run or an agent picking work from either could then implement
merged work again.

## Changes in Detail

1. `work/spec-kanban-thrown-run.spec.edn` moves to
   `work/done/spec-kanban-thrown-run.spec.edn`, unchanged.
2. `work/QUEUE.md`, regenerated with `bb work:queue`, no longer lists it.

## Testing Plan

1. The file's content is byte-identical to main's copy.
2. Against main, the PR changes only the spec's path, `work/QUEUE.md` and
   this doc. Its first push carried #3294's change by mistake, because the
   branch was cut from a stale `FETCH_HEAD`; a later commit put those files
   back.

## Deployment Plan

None.

## Related Issues/PRs

1. [#3293](https://github.com/miniforge-ai/miniforge/pull/3293), which
   implemented the spec.

## Checklist

- [x] The spec's content is unchanged: byte-identical to main's copy.
- [x] `work/QUEUE.md` regenerated with `bb work:queue` after the move.
- [x] The diff against main is the move, the queue and this doc only.
