<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# chore(work): narrow rn-03 to its open N3 gaps and add rn-03b

## Overview

`work/rn-03-reliability-events.spec.edn` stays open, rewritten to the event
shapes main still gets wrong against N3 §3.17 and §3.18. A new spec,
`work/rn-03b-reliability-deployment-id.spec.edn`, depends on it and covers
the `:deployment/id` N3 requires on the four reliability events, with the
emitter, meta-loop and CLI changes that need. `work/rn-00-reliability-nines-dag.edn`
adds the rn-03b node and points its rn-04 entry at `work/done/`, where that
spec moved earlier.

## Motivation

A miniforge dogfood run on rn-03 reported the spec already satisfied, and its
verify and review phases passed. Its three acceptance
criteria are met on main by count: `reliability_schema_test.clj` has a schema
test and a constructor test for each of six events, and every constructor
asserts the envelope fields. The first version of this PR moved the spec to
`work/done/` on that basis.

Checked against the normative spec the criteria came from, main falls short in
five places:

| N3 requirement | Main |
|----------------|------|
| §3.17: `:deployment/id` REQUIRED on the four reliability events | None of the four schemas has it; the constructors do not take it |
| §3.17: window, budget tier and degradation mode values limited to N3's sets | The schemas accept any keyword, and the schema tests use values N3 does not allow |
| §3.17: SLI, SLO and budget values typed double | The schemas accept any number |
| §3.18: `repo-index/quality-computed` with `:repo/id`, `:revision/commit-sha` and `:quality/*` fields | `repo-index/quality-measured` with `:index/id` and `:index/*` fields |
| §3.18: `repo-index/canary-failed` | No such event; `repo-index/coverage-changed`, which N3 does not define, is a different event |

N3 Annex A.1 already lists the two repo-index rows as open work. The old spec
named the N3 event types in its target state but not in its acceptance
criteria, so a check of the criteria alone passed.

The shape gaps sit in event-stream alone. The deployment id does not: the
reliability engine's `compute-cycle!` publishes three of the reliability events
and the degradation manager's `publish-transition!` the fourth, the agent's
meta loop creates both, the CLI creates the meta loop once per process, and
nothing on main produces a deployment id. So that work is its own spec,
rn-03b. It decides two things N3 leaves open, and one about tests:

- Where the id comes from: `deployment.edn` in the miniforge home that the
  config component's `miniforge-home` names, the home the event stream's
  default events directory is already under. It is created with a random UUID
  on first use and read after. Creation writes a temporary file and hard-links
  it into place, so two processes starting at once agree on one id and
  neither reads a half-written file. A file that does not parse, or holds no
  usable id, is reported as an anomaly and left alone. The id is not a user
  config key, so `config.edn`, its schema and the `mf config` commands do not
  change; `mf config reset` rewrites only `config.edn`.
- What happens without one: `create-engine` and `create-degradation-manager`
  return an `:invalid-input` anomaly, so no reliability event goes out without
  an id. The CLI does not cache a meta-loop context that failed this way, and
  each function that uses the context has a stated result for it:
  - a workflow run fails with the anomaly's message, as it does when the
    operator consumer cannot start;
  - `mf operator serve` prints the message instead of its ready line and
    exits 1;
  - OPSV run control returns the anomaly, as it does for an unavailable
    supervisor;
  - the step that feeds the meta loop and the cycle run after a workflow
    do nothing.

  A run fails rather than emit reliability events without the id; that is
  deliberate. Every caller that passes no id on main is listed, tests
  included. The work may land in more than one PR, so the spec orders it
  for main to keep working after each: the id file, then the id passed
  through to the constructors, then the schemas and constructors that
  require it.
- Tests and the developer's home: tests in three files run the real meta-loop
  context creation. `operator_wiring_test.clj` and `operator_serve_test.clj`
  must point `miniforge-home` at a temporary directory; the projects
  integration test already does through its `with-throwaway-host` helper.

`repo-index/coverage-changed` has no emitter and no N3 contract, so rn-03
removes it rather than leaving an unrecorded event once its Annex A.1 row goes.
The two §3.18 events still have no emitter until rn-16, so rn-03 lists them in
Annex A.2, in a bullet dated on its own. Annex A's header date stays, because
some other A.2 rows are stale (main emits `workflow/cancelled`).

The rewritten acceptance criteria name the N3 fields, types and value sets, so
the next already-done check has to find them.

## Changes in Detail

| File | Change |
|------|--------|
| `work/rn-03-reliability-events.spec.edn` | Rewritten to the value sets, double types, `quality-computed` and `canary-failed`, the `coverage-changed` removal, the Annex A.1 cleanup and the Annex A.2 entries; scope is event-stream and N3 only; adds `:spec/priority` (medium, `reliability-taxonomy`) in place of the legacy `:priority :critical`, which the queue does not read; `:dag/blocks` drops the finished rn-04 and adds rn-03b and rn-16; `:workflow/type` becomes `:spec/workflow-type`, the key `work-spec-authoring` requires |
| `work/rn-03b-reliability-deployment-id.spec.edn` | New: `:deployment/id` on the four reliability events, the engine and degradation manager that put it on them (with reliability catalog messages for their anomalies), the meta-loop context that passes it, the CLI file it comes from and its failure cases (with CLI catalog messages), each caller's result when the context cannot be built, and the tests that must keep that file out of the developer's home; `:spec/priority :blocks` names rn-05 |
| `work/rn-05-degradation-modes.spec.edn` | `:dag/depends-on` adds rn-03b; adds `:spec/priority` (high, from its legacy `:priority`, `reliability-taxonomy`) whose `:blocked-by` lists rn-01, rn-02, rn-03 and rn-03b, because the queue reads readiness from `:blocked-by` and not from `:dag/depends-on` |
| `work/QUEUE.md` | Regenerated with `bb work:queue`; rn-03 and rn-03b are listed under the reliability-taxonomy theme, and rn-05 waits on its prerequisites |
| `work/rn-00-reliability-nines-dag.edn` | rn-03b node after rn-03; rn-04 `:spec` path points into `work/done/`; header comment notes that finished specs live there; spec count, effort breakdown, tier-1 count and new and extended component counts recounted from the nodes; the tier-1 summary notes that rn-03b starts after rn-03 and no longer marks the tier parallel; rn-05 depends on rn-03b, since it emits `degradation-mode-changed` |
| `docs/pull-requests/2026-12-22-claude-rn-03-done.md` | This doc |

## Testing Plan

- Each N3 §3.17 and §3.18 field set compared with the schemas in
  `components/event-stream/src/ai/miniforge/event_stream/schema.clj` on main.
- Searched components and bases on main for emitters of the six events: the
  reliability component's `engine.clj` and `degradation.clj` emit the four
  reliability events, created by the agent's `meta/loop.clj`; nothing emits
  the two repo-index events.
- Searched components, bases, development and projects on main for callers of
  `create-engine`, `create-degradation-manager`, `create-meta-loop-context`
  and `opsv-control/context`; rn-03b lists each production caller and test
  that passes no id.
- Traced every test on main that reaches `run-workflow-from-spec!`,
  `serve-cmd`, `start-process-control!` or `meta-loop-context!`. Most replace
  the runner or the context, or throw before the context is created. The tests
  that create it are in the three files rn-03b names.
- Checked that every path in both specs' `:spec/intent :scope` and every name
  they cite exists on main, apart from the new `deployment_id.clj` rn-03b adds.
- Every `:spec` path in `work/rn-00-reliability-nines-dag.edn` resolves to a
  file, and its effort breakdown and component counts match its nodes.
- Read `serve-cmd`, `register-workflow-control!`, `register-opsv-run-control!`
  and `opsv-control/register!` on main to confirm what each does with a
  context it cannot use today: serve prints ready whatever its start step
  returns, and OPSV register calls through a missing supervisor.
- `bb work:queue` regenerated the queue; markdownlint passes on the changed
  Markdown.

## Deployment Plan

None. The change is to work-tracking files only.

## Related Issues/PRs

- rn-04 moved to `work/done/` in miniforge-ai/miniforge#3233; this PR fixes
  the DAG path it left.
- `work/rn-16-index-quality.spec.edn` depends on the repo-index events rn-03
  now asks for.

## Checklist

- [x] rn-03 and rn-03b acceptance criteria name the N3 fields
- [x] `work/QUEUE.md` regenerated
- [x] No dangling spec paths in the rn-00 DAG
