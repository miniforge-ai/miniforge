<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a denied implement under :simple runs again

## Overview

In the `:simple` workflow, the first gate denial on an implement attempt
ended the run. This PR gives `:simple`'s implement phase `:on-fail :implement`,
the self-repair `canonical-sdlc` already has: a denied implement runs again
with the denial in its prompt.

## Motivation

Dogfood run 73 (`work/rn-16-index-quality.spec.edn`, `:simple`) failed after
10.8 minutes. The first DAG task's first implement attempt wrote ten files,
and the `:lint` gate denied it. The denial was correct: stratum-lint reports
SL003 on the new `index_quality/schema.clj` (4 layers, max 3). The task then
failed at once, and its five dependents with it.

The implement entry in `workflows/simple.edn` has no `:on-fail`, so a failed
implement has nowhere to go and the execution machine fails. `canonical-sdlc`
sets `:on-fail :implement` on implement for exactly this case. The earlier
`:simple` dogfood runs passed implement's gates on the first attempt; `:lint`
now runs stratum-lint, whose SL003 findings `--fix` cannot resolve, so this
path is now reached.

The task's error read "Implementation failed after exhausting retry budget".
That is the implement result's fallback message for a failure with no error
text; no retry ran.

## Changes in Detail

- `components/workflow/resources/workflows/simple.edn` and
  `simple-v2.0.0.edn`: implement gets `:on-fail :implement`. The loader reads
  the versioned file when a run names version 2.0.0 and the unversioned one
  otherwise, so both change.
- `simple_workflow_definition_test.clj`: a new test drives each workflow's
  execution machine through a completed plan and a failed implement and
  expects implement next.

DAG tasks under `:simple` get the same behaviour: `task-sub-workflow` copies
the parent's pipeline entries, `:on-fail` included.

## Behaviour change

A `:simple` run whose implement fails without a terminal verdict, a gate
denial among them, now retries implement. A terminal verdict still ends the
run. The retries are bounded the same way as `canonical-sdlc`'s:
`max-consecutive-phase-retries` (3) and `max-redirects` (5).

## Not in this PR

- The fallback message "Implementation failed after exhausting retry budget"
  still appears when a failed implement result carries no error text, whether
  or not a retry ran.

## Testing Plan

- [x] The new test fails on main for both workflow files: the machine has no
  current phase after the failed implement.
- [x] `clojure -M:dev:test` plus the project test paths: all 192 workflow
  component test namespaces and `configurable-integration-test`. 1185 tests,
  4542 assertions, 0 failures.
- [x] Both workflow files read as EDN.

## Related

- Dogfood run 73, the rn-16 re-run the operator asked for on 2026-12-14
- `components/workflow-software-factory/resources/workflows/canonical-sdlc-v2.0.0.edn`:
  the same self-repair on implement

## Checklist

- [x] Tests added
- [x] PR doc written
- [x] Pre-commit hook passes
