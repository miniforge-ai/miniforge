<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a multi-parent merge runs no hook step while the repository's config sets a hook key

## Overview

Before each git step of a multi-parent merge that can run a hook the repository's config defines, the merge now lists
that config, with the check `push-commit!` makes (`release/config-hooks-failure`). The steps are `worktree add`,
`merge`, the resolution `commit` and `update-ref`. While the config's local or worktree scope sets a hook key, or git
cannot list the config, the step does not run, and the merge fails with `:anomalies/dag-multi-parent-merge-failed`,
`:merge/reason :config-hooks` and the keys. The combine of a DAG's leaves uses the same merge, so a run whose leaves
merge in such a repository fails with `:dag-combined-output-failed`. Every merge git command also passes
`-c maintenance.auto=false -c gc.auto=0`.

## Motivation

1. git 2.54 and later run a hook the config defines (`hook.<name>.command`, on the events `hook.<name>.event` names)
   whatever `core.hooksPath` says. `--no-verify`, which the merge and the resolution commit pass, skips pre-commit,
   pre-merge-commit and commit-msg, and no other event. Each of the four steps can still run one: `worktree add` on
   post-checkout, `merge` on prepare-commit-msg and post-merge, `commit` on prepare-commit-msg and post-commit, and
   all four on reference-transaction.
2. The check runs before each step, not once per merge, because the resolution loop runs an agent between the merge
   and the resolution commit.
3. The check runs in the directory the step runs in, so it lists the config that step's git reads: the host
   repository's, plus the temp merge worktree's own for `merge` and `commit`.
4. A `git merge` or `git commit` ends by starting auto maintenance unless `maintenance.auto` is false (git 2.29 and
   later), or `git gc --auto` unless `gc.auto` is 0 (earlier git). With both off, a merge leaves no git process running
   on the host repository after it returns.

## Changes in Detail

1. `dag-merge-git`:
   1. `hook-running-steps`: the four steps, by their leading arguments.
   2. `config-refusal`: nil for any other step, or when `release/config-hooks-failure`, run in the step's directory,
      finds nothing. Otherwise the step's result without starting git: exit -1, the check's message as `:err`, and
      `:config-refusal` with the step and each hook key once.
   3. `run-git` returns that refusal instead of starting git, and passes `maintenance-off-args` to every command.
2. `dag-merge-anomaly/config-refusal-anomaly`: the anomaly, with `:dag.merge/config-hooks` naming the keys, or
   `:dag.merge/config-unchecked` when git could not list the config.
3. Its callers return it ahead of their own failure anomalies: the worktree setup in `dag-merge-attempt`,
   `write-ref-and-build-success` after `update-ref`, and `dag-merge-exec/merge-failure-anomaly`, which then does not
   look for conflicts. The resolution loop ends with `:resolution/reason :config-hooks` when its commit is refused.
4. `release-executor`: `config-hooks-failure`'s failure for a config that sets hook keys also holds them as
   `:config/hook-keys`. Its message is unchanged.
5. The workflow message catalog gains the two messages.
6. `I-DAG-MULTI-PARENT-MERGE` §3.1 describes the check and the maintenance options, and its test table gains a row.

## Limits

1. The check is bounded by release's `config-list-timeout-ms` (30 s), not by the run's deadline. An interrupt stops it,
   as it stops a push's check.
2. A hook key in the user's global or system config does not stop the merge: those scopes are the operator's, as in
   `push-commit!`. No test sets one, since the check reads the JVM's environment and the tests do not change it.

## Testing Plan

1. `dag-merge-git-test`, in the component, with the config check and `shell/sh` stubbed:
   1. `test-merge-git-starts-no-auto-maintenance`: git's argv holds the hooks directory's options, then
      `maintenance-off-args`, then the step's arguments.
   2. `test-a-step-that-can-run-a-hook-waits-for-the-config-check`: for each of the four steps, a config with hook keys
      or one git cannot list gives the refusal and starts no git, and a config with none starts git. The check runs in
      the step's directory with the hooks directory's options.
   3. `test-other-steps-start-without-the-check`: `worktree prune`, `worktree remove`, `rev-parse`, `merge-base`, `add`
      and `apply` start git with no check.
   4. `test-a-refused-step-gives-the-merge-anomaly`: the anomaly for a refusal with keys and for one without, and nil
      for a git failure that is no refusal.
   5. `test-a-refused-merge-or-ref-write-is-no-conflict-or-ref-failure`: a refused `merge` gives the config anomaly
      without listing conflicts, and a refused `update-ref` gives it in place of ref-write-failed.
2. In projects/miniforge/test, real git in a temp repository, the hook creating a marker file on every event a merge
   step can run one on. The best warm runs of three took 545, 759 and 592 ms.
   1. `dag-merge-config-hooks-integration-test/test-a-hook-the-config-defines-stops-the-merge`: two parents, the hook
      defined after they are committed; merge-failed with `:merge/reason :config-hooks` and the keys, no ref under
      `refs/miniforge/`, no marker.
   2. `dag-merge-config-hooks-integration-test/test-a-hook-defined-during-resolution-stops-its-commit`: a conflict whose
      resolution also defines the hook; `:resolution/reason :config-hooks`, no ref, no marker.
   3. `dag-combined-output-integration-test/test-apply-dag-success-fails-when-the-config-defines-a-hook`: two leaves;
      the run fails with `:dag-combined-output-failed` whose anomaly has `:merge/reason :config-hooks`, neither leaf's
      file is in the checkout, no marker.
3. From projects/miniforge with `-M:test:integration`: those namespaces with `merge-parent-branches-integration-test`,
   `merge-resolution-test`, `dag-merge-exec-test`, `dag-orchestrator-test` and `push-config-integration-test`, 106
   tests, 369 assertions, 0 failures, 0 errors, with git 2.48.1 first on `PATH` and again with git 2.54.0.
4. Twelve mutants, installed in memory. Each is killed, and with each restored the 106 tests pass again:
   1. `worktree add`, `merge`, `update-ref` or `commit` left out of `hook-running-steps`: killed by item 1.2, and by
      items 1.4, 1.5 and 2.2 for some.
   2. `maintenance-off-args` empty: killed by item 1.1.
   3. `run-git` without the check: killed by items 1.2, 1.4, 1.5 and 2.
   4. The scope rule reversed, so only the global, system and command-line scopes count: killed by item 2.
   5. The keys left out of `config-hooks-failure`'s failure: killed by item 2.1.
   6. The worktree setup without the config anomaly: killed by items 2.1 and 2.3.
   7. The ref write or `merge-failure-anomaly` without it: killed by item 1.5.
   8. The resolution's reason left as `:resolution-commit-failed`: killed by item 2.2.
5. With git 2.54.0 first on `PATH`, under the mutants of items 4.3 and 4.4 the hook runs and each row of item 2 finds
   its marker. With git 2.48.1, which runs no hook the config defines, those rows' other assertions kill them.

## Size

331 reportable lines in two commits, under the 600-line budget.

## Deployment Plan

No migration. A repository whose config defines a hook now fails a multi-parent merge until the hook keys are removed
from its config or moved to the user's global config.

## Related Issues/PRs

None.

## Checklist

1. Every new assertion fails under at least one mutant.
2. clj-kondo, cljfmt, stratum lint, and the commit and PR budgets pass.
3. Copilot review comments answered.
