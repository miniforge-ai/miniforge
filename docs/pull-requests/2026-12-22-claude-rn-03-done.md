<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): narrow rn-03 to its open N3 gaps

## Overview

`work/rn-03-reliability-events.spec.edn` stays open, rewritten to list only
what main still lacks against N3 §3.17 and §3.18, including the changes the
reliability engine's existing emitters need. The schemas, constructors, scope
mappings and tests main already has are named as done so an agent does not
redo them. `work/rn-00-reliability-nines-dag.edn` points its rn-04 entry at
`work/done/`, where that spec moved earlier, and its rn-03 entry names the
components the work now touches.

## Motivation

A miniforge dogfood run on rn-03 planned no tasks and reported the spec already
satisfied, and its verify and review phases passed. Its three acceptance
criteria are met on main by count: `reliability_schema_test.clj` has a schema
test and a constructor test for each of six events, and every constructor
asserts the envelope fields. The first version of this PR moved the spec to
`work/done/` on that basis.

Checked against the normative spec the criteria came from, main falls short in
four places:

| N3 requirement | Main |
|----------------|------|
| §3.17: `:deployment/id` REQUIRED on the four reliability events | None of the four schemas has it; the constructors do not take it |
| §3.17: window, budget tier and degradation mode values limited to N3's sets | The schemas accept any keyword, and the schema tests use values N3 does not allow |
| §3.18: `repo-index/quality-computed` with `:repo/id`, `:revision/commit-sha` and `:quality/*` fields | `repo-index/quality-measured` with `:index/id` and `:index/*` fields |
| §3.18: `repo-index/canary-failed` | No such event; `repo-index/coverage-changed`, which N3 does not define, is a different event |

N3 Annex A.1 already lists the two repo-index rows as open work. The old spec
named the N3 event types in its target state but not in its acceptance
criteria, so a check of the criteria alone passed.

The four reliability events have live emitters. The reliability engine's
`compute-cycle!` publishes three of them and the degradation manager's
`publish-transition!` the fourth, and the agent's meta loop creates both. Once
the schemas require `:deployment/id`, every one of those events needs it, and
nothing on main produces a deployment id. The spec therefore covers the
emitters too, and names the id's source: a `:deployment/id` key in the user
config, which the CLI fills with a generated id on first use and reuses after.
N3 §2.3 says only that the key identifies the emitting deployment, so this is a
choice the spec makes, not one N3 dictates.

`repo-index/coverage-changed` has no emitter and no N3 contract, so the spec
removes it rather than leaving an unrecorded event once its Annex A.1 row goes.

The rewritten acceptance criteria name the N3 fields, types and value sets, so
the next already-done check has to find them.

## Changes in Detail

| File | Change |
|------|--------|
| `work/rn-03-reliability-events.spec.edn` | Rewritten to the N3 gaps, the emitter changes they need, the `coverage-changed` removal and the Annex A.1 cleanup; scope adds `interface/events.clj`, the reliability component, the agent's meta loop and the CLI files that create it; adds `:spec/priority` (medium, `reliability-taxonomy`, blocking rn-05, rn-07 and rn-16) in place of the legacy `:priority :critical`, which the queue does not read; rn-16 added to `:dag/blocks`; `:workflow/type` becomes `:spec/workflow-type`, the key `work-spec-authoring` requires |
| `work/QUEUE.md` | Regenerated with `bb work:queue`; rn-03 is listed under the reliability-taxonomy theme |
| `work/rn-00-reliability-nines-dag.edn` | rn-04 `:spec` path points into `work/done/`; header comment notes that finished specs live there; rn-03 extends `:event-stream`, `:reliability` and `:agent`, effort `:M` |
| `docs/pull-requests/2026-12-22-claude-rn-03-done.md` | This doc |

## Testing Plan

- Each N3 §3.17 and §3.18 field set compared with the schemas in
  `components/event-stream/src/ai/miniforge/event_stream/schema.clj` on main.
- Searched components and bases on main for emitters of the six events: the
  reliability component's `engine.clj` and `degradation.clj` emit the four
  reliability events, created by the agent's `meta/loop.clj`; nothing emits
  the three repo-index events.
- Checked that every path in the spec's `:spec/intent :scope` and every name it
  cites exists on main.
- Every `:spec` path in `work/rn-00-reliability-nines-dag.edn` resolves to a
  file.
- `bb work:queue` regenerated the queue; markdownlint passes on the changed
  Markdown.

## Deployment Plan

None. The change is to work-tracking files only.

## Related Issues/PRs

- rn-04 moved to `work/done/` in miniforge-ai/miniforge#3233; this PR fixes
  the DAG path it left.
- `work/rn-16-index-quality.spec.edn` depends on the repo-index events this
  spec now asks for.

## Checklist

- [x] rn-03 acceptance criteria name the N3 fields
- [x] `work/QUEUE.md` regenerated
- [x] No dangling spec paths in the rn-00 DAG
