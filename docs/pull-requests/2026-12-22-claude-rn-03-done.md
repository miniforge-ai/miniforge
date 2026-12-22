<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): rn-03 is done on main

## Overview

`work/rn-03-reliability-events.spec.edn` moves to `work/done/`. Main already
meets its three acceptance criteria, so the queue no longer lists it as open
work. `work/rn-00-reliability-nines-dag.edn` now points its rn-03 and rn-04
entries at `work/done/`, where both specs are.

## Motivation

A miniforge dogfood run on rn-03 planned no tasks and reported the spec already
satisfied. Its verify and review phases passed. Checked against main, the
claim holds:

| Criterion | Where main meets it |
|-----------|---------------------|
| 6 event schemas defined with Malli | `components/event-stream/test/ai/miniforge/event_stream/reliability_schema_test.clj` has one schema test per event (`sli-computed`, `slo-breach`, `error-budget-update`, `degradation-mode-changed`, `repo-index-quality-measured`, `repo-index-coverage-changed`), each checking that a well-formed event passes `m/validate` and a malformed one fails |
| 6 constructor functions available | The same file has one constructor test per event, each checking that the constructor's output validates against its schema |
| Standard envelope fields present | Each constructor test asserts `:event/type`, a UUID `:event/id` and an instant `:event/timestamp` |

The rn-00 DAG still named `work/rn-04-sli-slo-engine.spec.edn` after rn-04
moved to `work/done/`. No code reads the DAG, but a path in it that resolves to
nothing misleads a reader, so this PR fixes both entries.

## Changes in Detail

| File | Change |
|------|--------|
| `work/done/rn-03-reliability-events.spec.edn` | Moved from `work/` |
| `work/QUEUE.md` | Regenerated with `bb work:queue`; the rn-03 row is gone |
| `work/rn-00-reliability-nines-dag.edn` | rn-03 and rn-04 `:spec` paths point into `work/done/` |
| `docs/pull-requests/2026-12-22-claude-rn-03-done.md` | This doc |

## Testing Plan

- Each acceptance criterion checked against `reliability_schema_test.clj` on
  main, as in the table above.
- Every `:spec` path in `work/rn-00-reliability-nines-dag.edn` resolves to a
  file.
- `bb work:queue` regenerated the queue; markdownlint passes on the changed
  Markdown.

## Deployment Plan

None. The change is to work-tracking files only.

## Related Issues/PRs

- rn-04 moved to `work/done/` earlier; this PR fixes the DAG path it left.

## Checklist

- [x] Spec moved to `work/done/`
- [x] `work/QUEUE.md` regenerated
- [x] No dangling spec paths in the rn-00 DAG
