<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): the phases after a DAG check the tasks' combined work

## Overview

When the plan splits a spec into a DAG, each task commits its work on its own
branch. The phases after the DAG (verify, then review and release when they
run) check the run's checkout, which held none of that work: verify tested the
unchanged checkout and could pass a run whose combined output was broken.

This change makes a finished DAG build one combined change and land it in the
run's checkout before the next phase:

- When the DAG succeeds, the branches of its leaf tasks (completed tasks no
  other task depends on) are merged into one commit, with the merge a task
  with several dependencies already gets.
- `apply-dag-success` applies that commit's changes to the run's checkout,
  uncommitted, all or nothing.
- A merge or landing failure fails the run; a conflict between the leaves is
  not resolved. A task that finished in an earlier attempt of a resumed run
  has no branch in this one, and the tasks after it started without its work,
  so a run that otherwise passes completes with warnings. A leaf that ran in
  this attempt without a worktree has no branch either; it is left out of the
  merge, as the copy step this replaces skipped it.

## Motivation

A `:simple` DAG run could report success while its final verify ran the test
suite on the checkout it started from. The tasks' own verify phases each
checked one task's branch, so nothing checked the tasks' work together.

The old path meant to cover this, `execution-dag-sync`, never ran, and a
separate change has removed it.
`dag-task-execution` put each sub-workflow's worktree path on its result, but
`workflow-result->dag-result` keeps only the task's id, description, status,
artifacts, metrics, pull request and branch, so `dag-finalize` never saw any
`:worktree-paths`. Had it run, it copied only uncommitted files, while each
task commits its work.

## Changes in detail

- New `dag-combined-output` namespace:
  - `leaf-task-ids`: completed tasks that no task in the plan depends on, in a
    stable order. Each leaf's branch already holds its dependencies' work.
  - `combine!`: merges the leaves' branches through
    `dag-merge/merge-parent-branches!` under a synthetic task id
    (`dag-combined-output`), so it gets the single-parent fast path, parent
    collapse a fan-in task gets. A conflict is not resolved: the merge runs
    with a resolution budget of no iterations (`no-resolution-budget`), so
    it ends before any edit or commit, with conflict markers or without (a
    file one leaf changes and another deletes has none). A resolution would
    be in the combined commit and in no task's branch or pull request.
    Returns a
    `:ready` map with the merge's branch and commit, `:unavailable` with the
    tasks that finished in an earlier attempt (`:pre-completed-ids`), which
    have no branch in this run and whose dependents started without their
    work, the merge's anomaly, or nil when no task completed or no leaf has a
    branch.
  - `land!`: diffs the combined commit against its merge base with the
    checkout's HEAD, checks the patch with `git apply --check`, then applies
    it. Binary changes, new files and deletions are carried. When the check
    fails, the checkout is left as it was. The changed paths and their modes
    come from `git diff --raw --no-renames`, so a rename lists both paths. A
    change to a submodule's revision, which `git apply` leaves out of an
    uncommitted change, gives an `:unsupported` anomaly before anything is
    applied. Both diffs pass `config-proof-diff-args`: `--no-textconv`, so a
    configured text conversion cannot put display text in the patch in place
    of the committed bytes, and `--ignore-submodules=none`, so
    `diff.ignoreSubmodules` or `submodule.<name>.ignore` cannot hide a
    submodule change from that check.
  - `with-combined-output` and `land-combined!`, the two entry points below.
- `dag-loop/execute-dag-loop`: a finished DAG's result carries
  `:combined-output` when its context sets `:dag/combine-output?`. Only the
  runner's DAG step (`execution-dag/dag-context`) sets it, because only it
  lands the output; the configurable runner's DAG step does not, so it runs
  no merge whose result it would ignore.
- `execution-dag/apply-dag-success`: lands `:combined-output` in
  `:execution/worktree-path`. A merge or landing anomaly fails the run with an
  `:execution/errors` entry and a response-chain failure
  (`:anomalies.workflow/dag-combined-output-failed`). The DAG's artifacts,
  spend and task pull requests are kept, as before. An unavailable output adds
  a `:dag-combined-output-unavailable` entry and sets
  `:execution/completed-with-warnings?`. That entry cannot become a later
  phase's failure: each phase selects its failure from the errors recorded
  after it started.
- `dag-merge-git/gitlink-mode`: the mode git records for a submodule's
  revision.
- New message keys: `:dag/combined-no-base`, `:dag/combined-does-not-apply`,
  `:dag/combined-landing-failed`, `:dag/combined-submodule-change`,
  `:dag/combined-unavailable`.
- `docs/user-guide/phases.md`: the landing step and its two failure modes.

### Behavior changes to note

- After a DAG, the run's checkout holds the tasks' combined changes,
  uncommitted, for the rest of the run and after it ends. A canonical run whose
  tasks opened pull requests still skips its own review and release; those
  pull requests are unchanged.
- With more than one leaf, the combined merge leaves a namespaced ref for
  `dag-combined-output` in the host repo, as each fan-in task's merge does. A
  single leaf's branch is used as it is.
- A checkout with its own uncommitted edits that clash with the tasks' changes
  now fails the run instead of being checked without the tasks' work.
- Leaves whose branches conflict fail the run; no resolution agent runs on
  the combined merge.
- Combined changes that move a submodule's revision fail the run.
- A governed run's verify and release read the capsule's own checkout, which
  a landing in the host worktree does not reach. That was so for the copy step
  this replaces too; the follow-up change makes such a run complete with a
  warning that says so.

## Testing plan

- `dag-combined-output-test`, with real git in a temp repo that is both the
  host repo and the run's checkout:
  - leaves are the completed tasks nothing depends on; unknown ids are left
    out
  - a failed DAG, or one with no completed task, gets no combined output; a
    caller that does not set `:dag/combine-output?` gets none and runs no
    merge
  - three task branches (one built on another) merge and land: a leaf's own
    change, a dependency's change through its dependent, a new file and a
    deletion; nothing is committed
  - changes that clash with a local edit leave the checkout as it was
  - tasks that finished in an earlier attempt make the output unavailable and
    are named, including one whose dependent ran in this attempt
  - leaves whose branches conflict give the merge's anomaly, and an
    `:agent-edit-fn` on the context is never called
  - a file one leaf changes and another deletes, a conflict with no
    markers, gives the merge's anomaly and no commit
  - combined changes that move a submodule's revision leave the checkout as
    it was, with `diff.ignoreSubmodules=all` set in the repo
  - with a textconv driver configured for the changed files, a changed file
    and an added file land with their committed bytes
  - a leaf that ran without a worktree is left out of the merge; with no leaf
    branched there is nothing to land
  - `apply-dag-success` lands the output before the next phase; a landing that
    does not apply fails the run and keeps its spend and artifacts; an
    unavailable output completes with warnings
- `dag-delivered-run-test`: a landing failure in a run whose tasks opened pull
  requests keeps those pull requests.
- The workflow component's full test suite passes.
- Mutation checks: merging with a no-op editor instead of the zero budget
  fails the changed-and-deleted test; dropping the budget also fails the
  conflict test; dropping the submodule check fails the submodule test;
  dropping `--ignore-submodules=none` fails the submodule test; dropping
  `--no-textconv` fails the textconv test.

## Deployment plan

No migration. A run resumed from a checkpoint finds no branch for the tasks
that finished before it, so it completes with warnings instead of checking a
partial tree as if it were whole.

## Related work

Follows the change that makes a canonical run treat its tasks' pull requests as
its delivery. Next: `:simple` gets a review phase after verify.

## Checklist

- [x] No commented-out tests
- [x] New behavior has tests
- [x] Docs updated (`docs/user-guide/phases.md`)
- [x] Focused PR
