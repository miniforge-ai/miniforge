<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(workflow): a multi-parent merge runs only hook-free git steps while the repository's config sets a hook key

## Overview

Before each git step of a multi-parent merge, the merge now lists the repository's config, with the check
`push-commit!` makes (`release/config-hooks-failure`). Six steps that write neither a ref nor the index are exempt:
`rev-parse`, `merge-base`, `cat-file`, `ls-files`, `worktree prune` and `worktree remove`. While the config's local or
worktree scope sets a hook key, or git cannot list the config, no other step runs, and the merge fails with
`:anomalies/dag-multi-parent-merge-failed`, `:merge/reason :config-hooks` and the keys. The combine of a DAG's leaves
uses the same git, so a run whose leaves merge or land in such a repository fails with `:dag-combined-output-failed`.
Every merge git command also passes `-c maintenance.auto=false -c gc.auto=0`.

## Motivation

1. git 2.54 and later run a hook the config defines (`hook.<name>.command`, on the events `hook.<name>.event` names)
   whatever `core.hooksPath` says. `--no-verify`, which the merge and the resolution commit pass, skips pre-commit,
   pre-merge-commit and commit-msg, and no other event. A step that writes the index runs post-index-change, and one
   that writes a ref runs reference-transaction. `worktree add` also runs post-checkout, `merge` prepare-commit-msg and
   post-merge, and `commit` prepare-commit-msg and post-commit.
2. The rule names the steps that need no check, so a git step added to the merge later is checked until someone puts it
   on that list. The two `worktree` cleanup steps are on it so a refused merge can still remove its temp worktree.
3. The check runs before each step, not once per merge, because the resolution loop runs an agent between the merge
   and the resolution's `add` and `commit`.
4. The check runs in the directory the step runs in: the host repository, or the temp merge worktree for the steps
   run there. The check's git and the step's start from the same environment, `release/local-git-env`, which leaves
   out the variables that bind git to a repository, such as `GIT_DIR`.
5. A `git merge` or `git commit` ends by starting auto maintenance unless `maintenance.auto` is false (git 2.29 and
   later), or `git gc --auto` unless `gc.auto` is 0 (earlier git). With both off, a merge leaves no git process running
   on the host repository after it returns.

## Changes in Detail

1. `dag-merge-git`:
   1. `hook-free-steps`: the six exempt steps, as `step-of` gives them, the subcommand and for `worktree` the one
      after it. Its docstring says why each writes no ref or index, and that `worktree remove` is among them only
      because the merge passes `--force`: without it git runs a status in the worktree, which writes the index.
   2. `config-refusal`: nil for an exempt step, or when `release/config-hooks-failure`, run in the step's directory,
      finds nothing. Otherwise the step's result without starting git: exit -1, the check's message as `:err`, and
      `:config-refusal` with the step and each hook key once.
   3. `run-git` returns that refusal instead of starting git, and passes `maintenance-off-args` to every command. It
      starts git with `release/local-git-env`, with or without the run's deadline. Once the run's deadline has passed,
      neither the check nor git starts (`deadline-passed`).
2. `dag-merge-anomaly/config-refusal-anomaly`: the anomaly, with `:dag.merge/config-hooks` naming the keys, or
   `:dag.merge/config-unchecked` when git could not list the config.
3. Its callers return it ahead of their own failure anomalies: the worktree setup in `dag-merge-attempt`,
   `write-ref-and-build-success` after `update-ref`, and `dag-merge-exec/merge-failure-anomaly`, which then does not
   look for conflicts. The resolution loop ends with `:resolution/reason :config-hooks` when its `add` or `commit` is
   refused, and its anomaly then carries the refusal's message, `:merge/hook-keys` and `:git/stderr`. A refused `diff`
   or `apply` while the combined output lands gives the landing's own failure.
4. `release-executor`: `config-hooks-failure`'s failure for a config that sets hook keys also holds them as
   `:config/hook-keys`. Its message is unchanged. A third argument, a limit in ms, ends the listing sooner than
   `config-list-timeout-ms` (30 s) when it is less. Under the run's deadline the merge passes the time left, and a check
   that fails once the deadline has passed gives the deadline's result, not a refusal.
5. The workflow message catalog gains the two messages.
6. `I-DAG-MULTI-PARENT-MERGE` §3.1 describes the check and the maintenance options, and its test table gains a row.

## Limits

1. Without a run deadline the check is bounded by release's `config-list-timeout-ms` (30 s). An interrupt stops it, as
   it stops a push's check.
2. A hook key in the user's global or system config does not stop the merge: those scopes are the operator's, as in
   `push-commit!`. No test sets one, since the check reads the JVM's environment and the tests do not change it.

## Testing Plan

1. `dag-merge-git-test`, in the component, with the config check and `shell/sh` stubbed. Each row's best warm run of
   three took under 1 ms.
   1. `test-merge-git-starts-no-auto-maintenance`: git's argv holds the hooks directory's options, then
      `maintenance-off-args`, then the step's arguments.
   2. `test-a-step-outside-the-hook-free-list-waits-for-the-config-check`: for `worktree add`, `merge`, `update-ref`,
      `commit`, `add`, `diff` and a made-up command, a config with hook keys or one git cannot list gives the refusal
      and starts no git, and a config with none starts git. The check runs in the step's directory with the hooks
      directory's options.
   3. `test-hook-free-steps-start-without-the-check`: `hook-free-steps` holds exactly the six steps, and each starts git
      with no check while the config sets hook keys.
   4. `test-a-refused-step-gives-the-merge-anomaly`: the anomaly for a refusal with keys and for one without, and nil
      for a git failure that is no refusal.
   5. `test-a-refused-merge-ref-write-or-add-gives-the-config-reason`: a refused `merge` gives the config anomaly
      without listing conflicts, a refused `update-ref` gives it in place of ref-write-failed, and a refused `add` in
      the resolution's commit fails with the refusal its `:config-hooks` reason reads.
   6. `test-merge-git-starts-without-the-hook-s-repository`: with `GIT_DIR` and `GIT_WORK_TREE` in the environment
      `release/local-git-env` starts from, the step's git starts without both, with and without the run's deadline.
   7. `test-a-step-after-the-deadline-starts-neither-the-check-nor-git`: past the run's deadline, with a config that
      sets hook keys, the step returns the deadline's result and runs no check and no git.
   8. `test-the-config-check-ends-by-the-deadline`: with 5000 ms left the check is limited to 5000 ms, and a check
      that fails once the deadline has passed gives the deadline's result.
   9. `release-executor.config-hooks-limit-test/test-a-limit-shortens-the-config-listing`: no limit, or one above 30 s,
      keeps 30 s; a limit below it is used; none left gives 1 ms.
2. In projects/miniforge/test, real git in a temp repository. The test hook creates a marker file on each event a merge
   step can run one on, post-index-change included.
   1. `dag-merge-config-hooks-integration-test/test-a-hook-the-config-defines-stops-the-merge`: two parents, the hook
      defined after they are committed; merge-failed with `:merge/reason :config-hooks` and the keys, no ref under
      `refs/miniforge/`, no marker.
   2. `dag-merge-config-hooks-integration-test/test-a-hook-defined-during-resolution-stops-its-commit`: a conflict whose
      resolution also defines the hook; `:resolution/reason :config-hooks` with the refusal's message and keys, no ref,
      no marker.
   3. `dag-combined-output-integration-test/test-apply-dag-success-fails-when-the-config-defines-a-hook`: two leaves;
      the run fails with `:dag-combined-output-failed` whose anomaly has `:merge/reason :config-hooks`, neither leaf's
      file is in the checkout, no marker.
   4. `dag-combined-output-integration-test/test-one-leaf-does-not-land-when-the-config-defines-a-hook`: one leaf, the
      hook defined after the combine; the landing fails naming the keys, the leaf's file is not in the checkout, no
      marker.
   5. Best warm runs of three: 813, 925, 900 and 889 ms.
3. From projects/miniforge with `-M:test:integration`: those namespaces with `merge-parent-branches-integration-test`,
   `merge-resolution-test`, `dag-merge-exec-test`, `dag-orchestrator-test`, `push-config-integration-test` and
   `config-hooks-limit-test`,
   143 tests, 650 assertions, 0 failures, 0 errors, with git 2.54.0 first on `PATH` and again with git 2.48.1.
4. Sixteen mutants, installed in memory. Each is killed, and with each restored the suite of item 3 passes again:
   1. `add` put on the exempt list: killed by items 1.2, 1.3 and 1.5, and on git 2.54 by item 2.2, whose hook runs at
      the resolution's `add`.
   2. `step-of` taking only the subcommand, so the `worktree` steps are no longer exempt: killed by items 1.2 and 1.3.
   3. `maintenance-off-args` empty: killed by item 1.1.
   4. `run-git` without the check: killed by items 1.2, 1.4, 1.5 and 2.
   5. The scope rule reversed, so only the global, system and command-line scopes count: killed by item 2.
   6. The keys left out of `config-hooks-failure`'s failure: killed by item 2.1.
   7. The worktree setup without the config anomaly: killed by items 2.1 and 2.3.
   8. The ref write or `merge-failure-anomaly` without it: killed by item 1.5.
   9. The resolution's reason left as `:resolution-commit-failed`: killed by item 2.2.
   10. `run-git` starting git with this process's environment: killed by item 1.6.
   11. `run-git` without `deadline-passed`: killed by item 1.7.
   12. The resolution's anomaly without the refusal's message and keys: killed by item 2.2.
   13. The check given no limit under the deadline: killed by item 1.8.
   14. A check that fails past the deadline given as a refusal: killed by item 1.8.
   15. `config-hooks-failure` ignoring its limit: killed by item 1.9.
5. With git 2.54.0 first on `PATH`, under the mutants of items 4.4 and 4.5 the hook runs and items 2.1 to 2.3 find
   their marker. With git 2.48.1, which runs no hook the config defines, those rows' other assertions kill them.

## Size

526 reportable lines in seven commits and a merge of main, under the 600-line budget. One commit restores the
`release-executor` test file `git_test.clj` to main's content after the pre-commit hook's stratum autofix had
relabelled it, and that commit carries a commit-budget override for that reason.

## Deployment Plan

No migration. In a repository whose config defines a hook, a multi-parent merge and the landing of a DAG's combined
output now fail until the hook keys are removed from that config or moved to the user's global config.

## Related Issues/PRs

None.

## Checklist

1. Every new assertion fails under at least one mutant.
2. clj-kondo, cljfmt, stratum lint, and the commit and PR budgets pass.
3. Copilot review comments answered.
