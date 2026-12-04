<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(gate): stale-references measures a change from the task's base, not HEAD

## Overview

The `:stale-references` gate read a changed file's pre-change content from
`git show HEAD:<path>` and listed changed files with `git diff HEAD`. Its
docstring assumed implement runs on uncommitted work. Phase-boundary
persistence now commits each attempt's work to the task branch, so from
the second implement attempt on, HEAD holds the earlier attempts' changes.

The gate now measures from the task's base commit, resolved the way the
`:no-secrets` and policy-pack gates resolve it
(`git-change/base-candidates`, then `git-change/resolve-base`), and falls
back to HEAD when none resolves.

## Motivation

In the Linux dogfood loop's run of `phase-transition-graph-validator`, this
caused both of the gate's denials.

The first attempt created `components/phase/src/ai/miniforge/phase/transition_graph.clj`,
which the base does not have, using `:err` and `:execution-error`. The
second attempt rewrote it without them. Measured from HEAD, the gate read
both keys as removed and listed users in
`components/phase-deployment/src/ai/miniforge/phase_deployment/shell/exec.clj`
and `eval/policy-fidelity/run.clj`. The third attempt changed only those
two files, which the spec does not cover, and policy-verify then blocked
verify on findings in them.

Later, an implement attempt added `:anomaly/message` to
`components/phase/src/ai/miniforge/phase/interface.clj`, and persistence
committed it. The fifth attempt dropped it again. The gate compared that
attempt with HEAD, read the key as removed, and searched for it repo-wide
because it is namespaced. It denied the attempt, listing eight CLI files
that use `:anomaly/message` (the anomaly component's key, which the base
never had in that file). That denial failed the implement phase, and the
run ended there.

The same cause hides real stale references. A rename that one attempt
made and persistence committed is no longer in `git diff HEAD` on the
next attempt, so an empty retry passes. The existing cumulative-diff
check (`check-judges-cumulative-worktree-diff-not-just-the-artifact`) only
covers uncommitted work.

## Changes in Detail

1. **`gate/stale_references.clj`.**
   - `change-base` returns the first resolvable of
     `git-change/base-candidates`: the artifact's `:code/base-refs`, the
     context's `:execution/task-base-refs`, then the environment's base
     SHA. Otherwise it returns `"HEAD"`. It resolves in the worktree, where
     every other git call in this gate runs.
   - `before-content` reads a file at that base, and
     `worktree-changed-paths` diffs the worktree against it, so committed
     and uncommitted changes since the base are both in the changed set.
   - `check-stale-references` resolves the base once when git is
     available and passes it to both.
   - The namespace docstring states the base and why HEAD is wrong.
2. **`stale_references.clj` spans 6 layers on `main` (SL003).** The commit
   uses `MINIFORGE_STRATUM_BUDGET_MODE=warn`, as #2609 and #2613 did, and
   adds no layer.

Limits:

- When no base SHA is recorded, the candidates fall back to the base
  branch's refs, as for the sibling gates. If that branch moved after the
  task started, lines added upstream read as removed here. Every executor
  path this loop has used records a base SHA.

## Testing Plan

1. **`stale-references-test`.**
   - `check-measures-a-retry-from-the-task-base` commits an attempt the way
     persistence does. A key that attempt added and the retry dropped is
     not a removal from the base: the gate passes with the base SHA and
     fails without it. A rename that attempt committed still denies an
     empty retry, naming `:skipped`.
   - `changed-paths-are-listed-as-named-on-disk` passes the base.
2. Both new cases fail on `main`: the first denies, and the second passes
   with no errors.
3. The gate, decide, scope, implementer gate-evidence, implement and phase
   registry tests pass.

## Deployment Plan

Ships with the next build. No configuration or data migration.

## Related Issues/PRs

- Sibling base resolution: `components/gate/src/ai/miniforge/gate/git_change.clj`, `base-candidates` and `resolve-base`.
- Earlier fixes to this gate: #2609, #2613.

## Checklist

- [x] Regression tests reproduce the dogfood failure and the hidden-rename case
- [x] No new layer in an over-budget file; override disclosed
- [x] Commit and PR budgets checked
