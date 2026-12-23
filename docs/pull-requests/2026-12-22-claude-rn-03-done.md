<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): narrow rn-03 to its open N3 gaps

## Overview

`work/rn-03-reliability-events.spec.edn` stays open, rewritten to list only
what main still lacks against N3 §3.17 and §3.18. The schemas, constructors and
tests main already has are named as done so an agent does not redo them.
`work/rn-00-reliability-nines-dag.edn` points its rn-04 entry at `work/done/`,
where that spec moved earlier.

## Motivation

A miniforge dogfood run on rn-03 planned no tasks and reported the spec already
satisfied, and its verify and review phases passed. Its three acceptance
criteria are met on main by count: `reliability_schema_test.clj` has a schema
test and a constructor test for each of six events, and every constructor
asserts the envelope fields. The first version of this PR moved the spec to
`work/done/` on that basis.

Checked against the normative spec the criteria came from, main falls short in
three places:

| N3 requirement | Main |
|----------------|------|
| §3.17: `:deployment/id` REQUIRED on the four reliability events | None of the four schemas has it; the constructors do not take it |
| §3.18: `repo-index/quality-computed` with `:repo/id`, `:revision/commit-sha` and `:quality/*` fields | `repo-index/quality-measured` with `:index/id` and `:index/*` fields |
| §3.18: `repo-index/canary-failed` | No such event; `repo-index/coverage-changed` is a different event |

N3 Annex A.1 already lists the two repo-index rows as open work. The old spec
named the N3 event types in its target state but not in its acceptance
criteria, so a check of the criteria alone passed. `rn-16-index-quality`
depends only on rn-03 and emits both N3 repo-index events, so marking rn-03
done would have shown rn-16 as unblocked while the schemas it needs are
missing.

The rewritten spec's acceptance criteria name the N3 fields, so the next
already-done check has to find them. Nothing outside event-stream emits any of
these events on main, so the changes stay within event-stream and N3's annex.

## Changes in Detail

| File | Change |
|------|--------|
| `work/rn-03-reliability-events.spec.edn` | Rewritten to the three N3 gaps and the Annex A.1 cleanup; adds `:spec/priority` (medium, `reliability-taxonomy`) in place of the legacy `:priority :critical`, which the queue does not read, and rn-16 to `:dag/blocks`; `:workflow/type` becomes `:spec/workflow-type`, the key `work-spec-authoring` requires |
| `work/QUEUE.md` | Regenerated with `bb work:queue`; rn-03 is listed under the reliability-taxonomy theme |
| `work/rn-00-reliability-nines-dag.edn` | rn-04 `:spec` path points into `work/done/`; header comment notes that finished specs live there |
| `docs/pull-requests/2026-12-22-claude-rn-03-done.md` | This doc |

## Testing Plan

- Each N3 §3.17 and §3.18 field set compared with the schemas in
  `components/event-stream/src/ai/miniforge/event_stream/schema.clj` on main.
- Searched components and bases on main for emitters of the six events: none
  outside event-stream.
- Every `:spec` path in `work/rn-00-reliability-nines-dag.edn` resolves to a
  file.
- `bb work:queue` regenerated the queue; markdownlint passes on the changed
  Markdown.

## Deployment Plan

None. The change is to work-tracking files only.

## Related Issues/PRs

- rn-04 moved to `work/done/` earlier; this PR fixes the DAG path it left.
- `work/rn-16-index-quality.spec.edn` depends on the repo-index events this
  spec now asks for.

## Checklist

- [x] rn-03 acceptance criteria name the N3 fields
- [x] `work/QUEUE.md` regenerated
- [x] No dangling spec paths in the rn-00 DAG
