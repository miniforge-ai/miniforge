<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(cli): a work spec whose run throws moves to work/failed

**PR:** [#3293](https://github.com/miniforge-ai/miniforge/pull/3293)
**Branch:** `mf/fix-the-exception-path-in-run-workflow-f-8936942f`

## Overview

`run-workflow-from-spec!` moves a spec under `work/` to
`work/in-progress/` when a run starts (`spec-kanban/start-spec!`) and to
`work/done/` or `work/failed/` when the run returns (`finish-spec!`). A run
that threw skipped `finish-spec!`: the spec stayed in `work/in-progress/`,
where stale copies collected, and its checkpoint manifest kept pointing
there.

Now, when the run fails by throwing, the pipeline call's catch files the
spec under `work/failed/` (`finish-spec-on-throw!`), points the run's
checkpoint manifest there, and rethrows the run's own exception. An
interrupted run is a cancellation (`execution/thrown-failure-class` gives it
no class), and its spec stays in `work/in-progress/`, as a returned
cancelled run's does. A start refused because another process holds the
run id's owner lock files its own spec but leaves the manifest under that
id alone: it is the live run's.

Not in this change: the checkout still has the spec's original tracked path
deleted, as it does after a returned run, so `bb dogfood`'s clean-tree check
refuses the next run until the move is committed. Run 8 itself, which
returned, left its checkout in that state.

Miniforge wrote this change in dogfood run 8, from
`work/spec-kanban-thrown-run.spec.edn`. The supervising session then fixed
the checkpoint root the throw path searched, kept interrupted runs in
progress, kept a refused start off the live run's manifest, repointed the
manifest under the id the run actually owned, and added runner-level tests.

## Motivation

A dogfood run that throws (for example a namespace that fails to load)
should file its spec as a returned failed run does. Before this change its
spec stayed in `work/in-progress/`, stale copies collected there, and a
resume of the run looked for the spec where it no longer belonged.

## Changes in Detail

1. `spec-kanban/finish-spec-on-throw!` takes the run's provenance, the id
   the pipeline adopted as its `:execution/id`, and the options the
   pipeline ran with. It moves the spec to `work/failed/` and calls
   `workflow/record-spec-path!`, which resolves the checkpoint root from
   those options as the pipeline does. A root given through the run's
   execution options is therefore the one searched. It returns nil and
   never throws:
   1. a run with no manifest only moves the file;
   2. a manifest that could not be updated is warned about on stderr, as
      `finish-spec!` does;
   3. a failed move is warned about on stderr
      (`:workflow-runner/finish-spec-on-throw-failed`), and an interrupt
      during it is kept on the thread.
2. `run-workflow-from-spec!` calls it in the pipeline call's catch with
   `context`, the options it gave the pipeline, then rethrows. As generated,
   the call passed `(get opts :checkpoint/root)`, which misses a root given
   through `:execution-opts`; the manifest under that root would have kept
   pointing at `work/in-progress/`. It calls it only for a thrown failure
   that has a class, the same test that already decides whether the
   meta-loop cycle runs; as generated it also filed interrupted runs under
   `work/failed/`. It passes the run id only when the pipeline called the
   context's `:on-run-owned`, which `run-pipeline` calls once it holds the
   id's owner lock and never for a refused start; otherwise it passes nil,
   and only the spec file moves. The id it passes is the one the callback
   received, not the `workflow-id` it asked for: the run's `:execution-opts`
   can set `:workflow-id`, which `create-workflow-context` merges over it.
3. `spec-run-harness/run-spec!` takes an optional spec and options, so a
   test can run a real work spec through `run-workflow-from-spec!`.

## Testing Plan

1. `thrown_run_spec_test` runs `run-workflow-from-spec!` with the real
   `start-spec!` on a temp work spec:
   1. The pipeline writes a manifest under a root given in
      `:execution-opts`, then throws. The caller gets the identical
      exception, the spec is in `work/failed/`, and the manifest names it.
   2. The move to `work/failed/` fails. The caller still gets the identical
      exception, the spec stays in `work/in-progress/`, and stderr carries
      the failure.
   3. The pipeline throws an `InterruptedException`. The caller gets it,
      and the spec stays in `work/in-progress/`.
   4. The pipeline refuses the start as `run-pipeline` does when the owner
      lock is busy: it throws a `:conflict` anomaly without calling
      `:on-run-owned`. A manifest under the run id, the live run's, still
      names its own spec, and this attempt's spec is in `work/failed/`.
      `run-pipeline`'s side of that contract is tested in the workflow
      component (`run-pipeline-calls-on-run-owned-only-as-the-owner-test`).
   5. `:execution-opts` sets the run id. The manifest under that id follows
      the spec to `work/failed/`.
2. `kanban_test` covers `finish-spec-on-throw!` alone: a spec outside
   `work/` is not moved; the spec moves with or without a manifest; an
   anomaly from `record-spec-path!` and a failed move are warned about.
3. On the JVM: `thrown-run-spec-test`, `kanban-test`,
   `spec-kanban-tracking-test`, `run-identity-test`, `meta-loop-feed-test`,
   `runner-control-wiring-test` and `manifest-wiring-test`, 54 tests, 120
   assertions, 0 failures.
4. Mutations, each failing a test:
   1. The call site reading `(get opts :checkpoint/root)` again: 1 failure.
   2. No call in the catch: 4 failures.
   3. A failed move escaping `finish-spec-on-throw!`: 2 failures.
   4. Filing an interrupted run under `work/failed/`: 2 failures.
   5. Repointing the manifest without owning the run id: 1 failure.
   6. Not passing `:on-run-owned` to the pipeline: 2 failures, 1 error.
   7. Repointing the id the runner asked for, not the one the run owned:
      1 failure.

## Deployment Plan

None. The change applies to the next spec run.

## Related Issues/PRs

1. Spec: `work/spec-kanban-thrown-run.spec.edn`.
2. Dogfood run 7 failed on judge findings before reaching release; #3290
   fixed those, and run 8 produced this PR.

## Checklist

- [x] Apache 2.0 header on the new test file
- [x] clj-kondo clean on changed files
- [x] New user-facing text in the cli message catalog
- [x] Tests pass on the JVM
