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
owned, took the run's owner lock again for the cleanup, and added
runner-level tests.

## Motivation

A dogfood run that throws (for example a namespace that fails to load)
should file its spec as a returned failed run does. Before this change its
spec stayed in `work/in-progress/`, stale copies collected there, and a
resume of the run looked for the spec where it no longer belonged.

## Changes in Detail

1. `spec-kanban/finish-spec-on-throw!` takes the run's provenance and its
   owner, `{:run-id :checkpoint-root}`: the id the pipeline held the owner
   lock for and the root it pinned, nil when it held none. It moves the
   spec to `work/failed/` and, given an owner, calls
   `workflow/record-spec-path!` under that root. With an owner both run
   under the run's owner lock, taken again: `run-pipeline` released it
   when it threw, and a retry that claimed the id since owns the spec and
   the manifest. A busy lock leaves both alone and is warned about. It
   returns nil and never throws:
   1. a run with no manifest only moves the file;
   2. a manifest that could not be updated is warned about on stderr, as
      `finish-spec!` does;
   3. a failed move is warned about on stderr
      (`:workflow-runner/finish-spec-on-throw-failed`), and an interrupt
      during it is kept on the thread.
2. `run-workflow-from-spec!` calls it in the pipeline call's catch, then
   rethrows.
   1. It calls it only for a thrown failure that has a class, the same test
      that already decides whether the meta-loop cycle runs. As generated it
      also filed interrupted runs under `work/failed/`.
   2. It skips it when the thrown value is the owner lock's busy refusal
      (`workflow/run-owner-busy?`): another process runs that id, possibly
      from the same spec file.
   3. The id and root it passes are the ones the pipeline's
      `:on-run-owned` callback received, nil when it never fired. The
      run's `:execution-opts` can set `:workflow-id`, which
      `create-workflow-context` merges over the generated one, and
      `run-pipeline` pins the root's physical path, so a root alias
      retargeted mid-run does not move the run's checkpoints. As generated,
      the call passed the generated id and `(get opts :checkpoint/root)`,
      which also missed a root given through `:execution-opts`.
3. `finish-spec!` and `finish-spec-on-throw!` share `record-spec-move!`,
   which repoints the manifest and warns when it cannot. `finish-spec!`
   keeps its behaviour; its nested conditionals are now one guard.
4. In the workflow component, `run-pipeline` now calls `:on-run-owned` with
   the run id and the pinned checkpoint root, and the interface exposes
   `run-owner-busy?` and `with-run-owner`. The one production callback, resume's
   `publish-as-owner!`, takes and ignores the root.
5. `spec-run-harness/run-spec!` takes an optional spec and options, so a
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
      lock is busy: it throws the lock's `:conflict` anomaly, naming the live
      owner, without calling `:on-run-owned`. The spec stays in
      `work/in-progress/`, and a manifest under the run id, the live run's,
      still names its own spec.
   5. `:execution-opts` sets the run id. The manifest under that id follows
      the spec to `work/failed/`.
   6. The callback reports a pinned root other than the one the options
      name now. The manifest under the pinned root follows the spec; one
      under the same id at the other root is left alone.
   7. The pipeline owns the run and throws while a retry holds the run's
      owner lock. The spec stays in `work/in-progress/`, and the retry's
      manifest still names its spec.
2. `run_owner_lock_test`: `busy?` is true only for a second claim of a held
   run, not for the held lock, a conflict naming no owner, or another
   anomaly type; `run-pipeline` calls `:on-run-owned` with the root's real
   path and never for a refused start.
3. `kanban_test` covers `finish-spec-on-throw!` alone: a spec outside
   `work/` is not moved; the spec moves with or without a manifest; an
   anomaly from `record-spec-path!` and a failed move are warned about;
   with the owner lock held by a retry, nothing moves, nothing is
   repointed, and the warning names the run.
4. On the JVM: `thrown-run-spec-test`, `kanban-test`,
   `spec-kanban-tracking-test`, `run-identity-test`, `meta-loop-feed-test`,
   `runner-control-wiring-test`, `manifest-wiring-test`, `resume-test`,
   `resume-spec-drift-test`, `run-owner-lock-test` and `host-restore-test`,
   114 tests, 835 assertions, 0 failures.
5. Mutations, each run on the code as it stood when it was added, each
   failing a test:
   1. Searching the root the options name instead of the pinned one: 2
      failures.
   2. No call in the catch: 4 failures.
   3. A failed move escaping `finish-spec-on-throw!`: 2 failures.
   4. Filing an interrupted run under `work/failed/`: 2 failures.
   5. Repointing the manifest without owning the run id: 1 failure.
   6. Not passing `:on-run-owned` to the pipeline: 2 failures, 1 error.
   7. Repointing the id the runner asked for, not the one the run owned:
      1 failure.
   8. Filing the spec of a start refused by a busy lock: 2 failures.
   9. `run-pipeline` calling `:on-run-owned` without the root: 1 failure.
   10. The cleanup not taking the owner lock again: 5 failures.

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
