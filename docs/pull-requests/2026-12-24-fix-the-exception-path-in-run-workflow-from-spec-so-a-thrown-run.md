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

Now, when the run fails by throwing, its spec is filed under
`work/failed/` (`finish-spec-on-throw!`), the run's checkpoint manifest is
pointed there, and the run's own exception is rethrown. A run that threw
while it held its owner lock is filed from `run-pipeline`'s new
`:on-run-thrown` callback, before the lock is released, so no retry can
claim the run first. A run that threw before taking the lock has no
manifest of its own, and only its spec file moves. A run that returned,
and then threw while its result was published or printed, is filed from
its result, as a returned run is. An
interrupted run is a cancellation (`execution/thrown-failure-class` gives it
no class), and its spec stays in `work/in-progress/`, as a returned
cancelled run's does. A start refused because another process holds the
run id's owner lock leaves the spec and the manifest under that id alone:
the live run may be running the same file.

Not in this change:

1. A returned run's `finish-spec!` also runs after `run-pipeline` released
   the owner lock, so a retry that claims the id in that window can have
   its spec moved and its manifest repointed. That path is unchanged here.
2. The checkout still has the spec's original tracked path deleted, as it
   does after a returned run, so `bb dogfood`'s clean-tree check refuses the
   next run until the move is committed. Run 8 itself, which returned, left
   its checkout in that state.

Miniforge wrote this change in dogfood run 8, from
`work/spec-kanban-thrown-run.spec.edn`. The supervising session then fixed
the checkpoint root the throw path searched, kept interrupted runs in
progress, kept a refused start off the live run's spec and manifest,
repointed the manifest under the id and checkpoint root the run actually
owned, moved the filing inside the run's owner lock, and added runner-level
tests.

## Motivation

A dogfood run that throws (for example a namespace that fails to load)
should file its spec as a returned failed run does. Before this change its
spec stayed in `work/in-progress/`, stale copies collected there, and a
resume of the run looked for the spec where it no longer belonged.

## Changes in Detail

1. In the workflow component, `run-pipeline` takes `:on-run-thrown`,
   `(fn [run-id checkpoint-root thrown throwable])`. When the run, or its
   `:on-run-owned` callback, throws after taking its owner lock, it is
   called with the root's pinned physical path while the lock is still
   held, then the run's exception is rethrown.
   A start the lock refuses never calls it. The interface also exposes
   `run-owner-busy?`, true only for the lock's busy refusal.
2. `spec-kanban/finish-spec-on-throw!` takes the run's provenance and its
   owner, `{:run-id :checkpoint-root}`, nil when the run never held the
   lock. It moves the spec to `work/failed/` and, given an owner, repoints
   the manifest under that root. It returns nil and never throws:
   1. a run with no manifest only moves the file;
   2. a manifest that could not be updated is warned about on stderr, as
      `finish-spec!` does;
   3. a failed move is warned about on stderr
      (`:workflow-runner/finish-spec-on-throw-failed`), and an interrupt
      during it is kept on the thread (`try-filing!`).
3. `run-workflow-from-spec!` passes `thrown-spec-filer` as
   `:on-run-thrown`. For a thrown failure with a class, the test that
   already decides whether the meta-loop cycle runs, it calls
   `finish-spec-on-throw!` with the id and pinned root it was given. The
   run's `:execution-opts` can set `:workflow-id` over the generated one,
   and an alias of the root can be retargeted mid-run, so both come from
   the pipeline. An interrupted run has no class and is left in progress.
4. The runner wraps the pipeline (`result-recorder`) to record the result
   it returned. One function, `settle-spec!`, settles the spec on both
   paths:
   1. a run that returned is finished from its result (`finish-spec!`),
      also when publishing or printing the result threw afterwards;
   2. an interrupted run's spec stays in progress;
   3. a run that threw as its owner was already filed under the lock, so
      a failed move there is not retried outside it, and the lock's busy
      refusal leaves the spec alone: another process runs that id,
      possibly from the same spec file;
   4. a run that threw before taking the lock has no manifest of its own,
      and only its file moves.

   On the throw path the runner calls it through `try-filing!`, so a
   failure there (a move to `work/done/` that fails) is warned about and
   the run's own exception is still rethrown. Whether the meta-loop cycle
   runs is decided apart from the filing (`cycle-runs?`): not for a cancel
   (a returned cancelled result, or an interrupt), as before.
5. `finish-spec!` and `finish-spec-on-throw!` share `record-spec-move!`,
   which repoints the manifest and warns when it cannot. `finish-spec!`
   keeps its behaviour; its nested conditionals are now one guard.
6. `spec-run-harness/run-spec!` takes an optional spec and options, so a
   test can run a real work spec through `run-workflow-from-spec!`.

As generated, the catch filed every thrown run, interrupted ones included,
under the generated id and `(get opts :checkpoint/root)`, after the owner
lock was released.

## Testing Plan

1. `thrown_run_spec_test` runs `run-workflow-from-spec!` with the real
   `start-spec!` on a temp work spec. Its fake pipelines call
   `:on-run-thrown` as `run-pipeline` does for a run that throws as owner.
   1. The pipeline writes a manifest under a root given in
      `:execution-opts`, then throws. The caller gets the identical
      exception, the spec is in `work/failed/`, and the manifest names it.
   2. The move to `work/failed/` fails under the lock. The caller still
      gets the identical exception, the spec stays in `work/in-progress/`,
      stderr carries the failure, and the catch makes no second attempt.
   3. `:execution-opts` sets the run id. The manifest under that id follows
      the spec to `work/failed/`.
   4. The callback reports a pinned root other than the one the options
      name now. The manifest under the pinned root follows the spec; one
      under the same id at the other root is left alone.
   5. The pipeline throws before owning the run. The spec is filed, and a
      manifest under the id is left alone.
   6. The pipeline refuses the start as `run-pipeline` does when the owner
      lock is busy, with the lock's `:conflict` anomaly naming the live
      owner. The spec stays in `work/in-progress/`, and the live run's
      manifest still names its own spec.
   7. The pipeline throws an `InterruptedException`. The caller gets it,
      and the spec stays in `work/in-progress/`.
   8. The pipeline writes a manifest and returns a completed result, then
      printing the result throws. The caller gets that exception, the spec
      is in `work/done/`, and the manifest names it.
   9. As 8, with the move to `work/done/` failing. The caller still gets
      the printing's exception, the spec stays in `work/in-progress/`,
      stderr carries the failure, and the meta-loop cycle still runs.
2. `run_owner_lock_test`: `run-pipeline` calls `:on-run-thrown` once, with
   the run id, the root's real path and the throw, while this process
   still owns the run, rethrows the run's exception, and releases the lock
   afterwards. A throwing `:on-run-owned` callback reaches it the same way;
   a refused start never calls it. `busy?` is true only for a
   second claim of a held run.
3. `meta_loop_feed_test` gains a returned cancelled run, after which no
   cycle starts.
4. `kanban_test` covers `finish-spec-on-throw!` alone: a spec outside
   `work/` is not moved; the spec moves with or without a manifest; an
   anomaly from `record-spec-path!` and a failed move are warned about.
5. On the JVM: `thrown-run-spec-test`, `kanban-test`,
   `spec-kanban-tracking-test`, `run-identity-test`, `meta-loop-feed-test`,
   `runner-control-wiring-test`, `manifest-wiring-test`, `resume-test`,
   `resume-spec-drift-test`, `run-owner-lock-test`, `host-restore-test` and
   `runner-test`, 151 tests, 949 assertions, 0 failures. Stratum lint
   passes on the changed sources.
6. Mutations of the final code, each failing a test:
   1. The catch filing again after the run threw as its owner: 1
      failure.
   2. The callback filing an interrupted run: 2 failures.
   3. `run-pipeline` not calling `:on-run-thrown`: 1 failure.
   4. `:on-run-owned` called outside the region that reports throws: 1
      failure.
   5. The runner not recording the returned result: 3 failures.
   6. The throw path settling the spec without `try-filing!`: 2 failures.
   7. The cycle skipped when the filing failed: 1 failure.
   8. The cycle decided from the throw alone, ignoring a returned
      result: 1 failure.
   9. Earlier rounds, on the code as it stood then: no filing call (4
      failures), a failed move escaping (2), filing a busy refusal (2),
      the generated id instead of the owned one (1), the options' root
      instead of the pinned one (2).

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
