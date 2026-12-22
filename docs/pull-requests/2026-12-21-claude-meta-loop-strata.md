<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# refactor(agent): move the context cycle out of the meta loop namespace

## Overview

Moves `run-cycle-from-context!` from `ai.miniforge.agent.meta.loop` into
its own namespace and names the loop's empty metrics store in a `let`, so
the loop namespace fits in three layers. Behaviour does not change.

## Motivation

This is the precursor for the last change of
`work/rn-04-sli-slo-engine.spec.edn`, which feeds each spec-driven run's
event stream into the meta loop's metrics store. That change edits
`ai.miniforge.agent.meta.loop`, and the pre-commit stratum lint rejects any
commit that touches the file as it is on main: its reference graph has four
layers, one more than the limit of three. Two chains reach the fourth layer:

- `empty-metrics-store` → `context-map` → `event-stream-context` →
  `create-meta-loop-context`
- the pipeline stages → `execute-cycle` → `run-meta-loop-cycle!` →
  `run-cycle-from-context!`

This change shortens both chains by one.

## Changes in detail

- `run-cycle-from-context!` moves to a new namespace,
  `ai.miniforge.agent.meta.context-cycle`, unchanged apart from calling
  `meta-loop/run-meta-loop-cycle!` by its alias. It wraps a context's own
  `:metrics-store` around `run-meta-loop-cycle!`, so it sits above
  everything else in the loop namespace. `interface.meta` now points at the
  new namespace; `agent.interface` points at `interface.meta` as before, so
  no caller changes.
- `empty-metrics-store` becomes a `let` binding in `context-map`, its only
  caller, so the map `context-map` builds stays a literal of names.
- Most of the diff is the stratum autofix, which the pre-commit hook applies
  to every staged file with Layer headings: it regroups `loop.clj` and
  `interface/meta.clj` under regenerated headings and adds `^{:stratum n}`
  to each def. The loop namespace's docstring now names its three layers.
- In `loop_test.clj` the autofix would move three factories, and two tests
  with them, into Layer 1, because each factory called `make-timestamp`.
  The file's docstring and rule 400 keep factories in Layer 0 and tests in
  Layer 1, so the factories now call `(java.util.Date.)`, the whole of what
  `make-timestamp` did, and the file keeps main's order.
- The context-cycle test moves with its function into
  `context_cycle_test.clj`. It now seeds the store directly, in the shape
  `meta.sli-feed/process-event` writes, rather than through
  `record-workflow-outcome!`, which the next change removes. It also checks
  that the cycle computes SLIs from the store, and none from an empty store,
  where before it checked only that the result had its keys.

## Commits

Three commits, each within the 200-line commit budget:

1. The new namespace, its test and the `interface.meta` pointer.
2. `loop_test.clj` drops the test that moved and keeps its factories in
   Layer 0.
3. `loop.clj` drops its copy of `run-cycle-from-context!` and binds the
   empty store in `context-map`.

Between the first and last commit, `loop.clj` keeps an unused copy of
`run-cycle-from-context!`, so each commit's tests pass on their own. The
squash merge lands only the final state.

## Testing plan

The agent component's suite at the last commit: 733 tests, 3706
assertions, 0 failures. `loop-test` and `context-cycle-test` also pass at
each earlier commit. `context-cycle-test` fails if `run-cycle-from-context!`
passes the cycle anything other than the store's metrics: with an empty
metrics map the first `testing` block finds no SLIs.

## Deployment plan

No runtime change.

## Related work

The spec `work/rn-04-sli-slo-engine.spec.edn`. The change after this one
subscribes each spec-driven run's event stream to the metrics store and
removes `record-workflow-outcome!`.

## Checklist

- [x] Each commit passes the stratum lint and the commit budget
- [x] `context-cycle-test` fails with the store ignored
- [x] Agent suite green at the last commit
